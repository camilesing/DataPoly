// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.service;

import com.cs.common.enums.NodeStatusEnum;
import com.cs.common.exception.*;
import com.cs.core.dto.TopologyNodeResponse;
import com.cs.core.executor.AlarmHttpRequestFactory;
import lombok.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.Resource;
import java.util.*;

/**
 * Cluster topology: every Eureka instance of the deployment with the node metrics its actuator
 * publishes (memory / CPU / disk usage and the health status).
 */
@Slf4j
@Service
public class NodeService {

    /**
     * Eureka metadata key under which each service publishes its actuator management port
     * ({@code eureka.instance.metadata-map.management.port} in the services' application.yaml).
     * Package-private so the tests bind the instances they register to the very same key.
     */
     static final String MANAGEMENT_PORT_METADATA_KEY = "management.port";

    private static final RestTemplate restTemplate = new RestTemplate(new AlarmHttpRequestFactory());

    @Resource
    private DiscoveryClient discoveryClient;
    @Resource
    private ServiceUrlResolver serviceUrlResolver;

    public String getGatewayAddr() {
        return serviceUrlResolver.resolveGateway();
    }

    public String getApiPrefix() {
        return serviceUrlResolver.getGatewayApiPrefix();
    }

    public List<TopologyNodeResponse> getNodesTopology() {
        List<String> serviceIds = discoveryClient.getServices();
        if (CollectionUtils.isEmpty(serviceIds)) {
            return Collections.emptyList();
        }

        List<TopologyNodeResponse> nodes = new ArrayList<>();
        for (String serviceId : serviceIds) {
            List<ServiceInstance> instances = discoveryClient.getInstances(serviceId);
            for (ServiceInstance instance : instances) {
                NodeMetrics metrics = fetchNodeMetrics(instance);
                nodes.add(
                        TopologyNodeResponse.builder()
                                .serviceId(instance.getServiceId())
                                .instanceId(instance.getInstanceId())
                                .host(instance.getHost())
                                .port(instance.getPort())
                                .memory(metrics.getMemory())
                                .cpu(metrics.getCpu())
                                .disk(metrics.getDisk())
                                .status(metrics.getStatus())
                                .build());
            }
        }
        return nodes;
    }

    /**
     * Fetch node metrics.
     */
    private NodeMetrics fetchNodeMetrics(ServiceInstance instance) {
        // Every probe in fetchMetricsFromActuator catches its own failure (health → warning, each
        // metric → 0), so an unreachable or misbehaving node cannot throw out of here
        String baseUrl = String.format("http://%s:%d", instance.getHost(), managementPort(instance));
        return fetchMetricsFromActuator(baseUrl);
    }

    /**
     * Port the actuator of the instance listens on. The actuator lives on a dedicated management
     * port ({@code management.server.port}), not on the service port any more, and every instance
     * publishes that port in its Eureka metadata. An instance without a usable entry — a node still
     * on the previous version, where the actuator answered on the service port — is probed on its
     * service port, which is exactly what used to happen, so a mixed-version cluster keeps working.
     */
    static int managementPort(ServiceInstance instance) {
        Map<String, String> metadata = instance.getMetadata();
        if (metadata != null) {
            String published = metadata.get(MANAGEMENT_PORT_METADATA_KEY);
            if (published != null) {
                try {
                    int port = Integer.parseInt(published.trim());
                    if (port > 0 && port <= 65535) {
                        return port;
                    }
                } catch (NumberFormatException e) {
                    // not a port number: fall through to the service port
                }
                log.debug("Ignoring {}={} of instance {}, not a usable port", MANAGEMENT_PORT_METADATA_KEY,
                        published, instance.getInstanceId());
            }
        }
        return instance.getPort();
    }

    /**
     * Fetch metrics from Actuator endpoints.
     */
    private NodeMetrics fetchMetricsFromActuator(String baseUrl) {
        NodeMetrics.NodeMetricsBuilder builder = NodeMetrics.builder();

        // Health status
        NodeStatusEnum status = checkHealth(baseUrl);
        builder.status(status);

        // Memory usage
        try {
            Integer memoryUsage = fetchMemoryUsage(baseUrl);
            builder.memory(memoryUsage);
        } catch (Exception e) {
            log.debug("Failed to fetch memory metric: {}", e.getMessage());
            builder.memory(0);
        }

        // CPU usage
        try {
            Integer cpuUsage = fetchCpuUsage(baseUrl);
            builder.cpu(cpuUsage);
        } catch (Exception e) {
            log.debug("Failed to fetch cpu metric: {}", e.getMessage());
            builder.cpu(0);
        }

        // Disk usage
        try {
            Integer diskUsage = fetchDiskUsage(baseUrl);
            builder.disk(diskUsage);
        } catch (Exception e) {
            log.debug("Failed to fetch disk metric: {}", e.getMessage());
            builder.disk(0);
        }

        return builder.build();
    }

    /**
     * Check health status.
     */
    private NodeStatusEnum checkHealth(String baseUrl) {
        try {
            ResponseEntity<Map> response = restTemplate.getForEntity(
                    baseUrl + "/actuator/health", Map.class);
            if (response.getBody() != null) {
                String healthStatus = (String) response.getBody().get("status");
                if ("UP".equalsIgnoreCase(healthStatus)) {
                    return NodeStatusEnum.normal;
                }
            }
            return NodeStatusEnum.warning;
        } catch (Exception e) {
            log.warn("Health check failed for {}: {}", baseUrl, e.getMessage());
            return NodeStatusEnum.warning;
        }
    }

    /**
     * Fetch memory usage percentage.
     */
    private Integer fetchMemoryUsage(String baseUrl) {
        Long used = fetchMetricValue(baseUrl, "jvm.memory.used");
        Long max = fetchMetricValue(baseUrl, "jvm.memory.max");
        if (used != null && max != null && max > 0) {
            return (int) ((used * 100) / max);
        }
        return 0;
    }

    /**
     * Fetch CPU usage percentage.
     */
    private Integer fetchCpuUsage(String baseUrl) {
        Double cpuUsage = fetchMetricValueDouble(baseUrl, "system.cpu.usage");
        if (cpuUsage != null) {
            return (int) (cpuUsage * 100);
        }
        return 0;
    }

    /**
     * Fetch disk usage percentage.
     */
    private Integer fetchDiskUsage(String baseUrl) {
        Long free = fetchMetricValue(baseUrl, "disk.free");
        Long total = fetchMetricValue(baseUrl, "disk.total");
        if (free != null && total != null && total > 0) {
            return (int) (((total - free) * 100) / total);
        }
        return 0;
    }

    /**
     * Fetch a long metric value from the Actuator metrics endpoint.
     */
    @SuppressWarnings("unchecked")
    private Long fetchMetricValue(String baseUrl, String metricName) {
        try {
            ResponseEntity<Map> response = restTemplate.getForEntity(
                    baseUrl + "/actuator/metrics/" + metricName, Map.class);
            if (response.getBody() != null) {
                List<Map<String, Object>> measurements = (List<Map<String, Object>>) response.getBody().get("measurements");
                if (measurements != null && !measurements.isEmpty()) {
                    Object value = measurements.get(0).get("value");
                    if (value instanceof Number) {
                        return ((Number) value).longValue();
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Failed to fetch metric {}: {}", metricName, e.getMessage());
        }
        return null;
    }

    /**
     * Fetch a double metric value from the Actuator metrics endpoint.
     */
    @SuppressWarnings("unchecked")
    private Double fetchMetricValueDouble(String baseUrl, String metricName) {
        try {
            ResponseEntity<Map> response = restTemplate.getForEntity(
                    baseUrl + "/actuator/metrics/" + metricName, Map.class);
            if (response.getBody() != null) {
                List<Map<String, Object>> measurements = (List<Map<String, Object>>) response.getBody().get("measurements");
                if (measurements != null && !measurements.isEmpty()) {
                    Object value = measurements.get(0).get("value");
                    if (value instanceof Number) {
                        return ((Number) value).doubleValue();
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Failed to fetch metric {}: {}", metricName, e.getMessage());
        }
        return null;
    }

    /**
     * Internal node metrics holder.
     */
    @Data
    @Builder
    private static class NodeMetrics {
        private Integer memory;
        private Integer cpu;
        private Integer disk;
        private NodeStatusEnum status;
    }
}
