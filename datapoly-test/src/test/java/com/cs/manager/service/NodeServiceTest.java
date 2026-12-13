// Use of this source code is governed by a BSD-style license
package com.cs.manager.service;

import com.cs.common.enums.NodeStatusEnum;
import com.cs.core.dto.TopologyNodeResponse;
import com.cs.deploy.ConfigFiles;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;

import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * Cluster topology assembly for {@link NodeService}. The actuator metrics are
 * served by local {@link HttpServer}s so the parsing and fallback branches of
 * the HTTP probes are exercised for real; the discovery client and the url
 * resolver are stubs.
 *
 * <p>The actuator lives on a dedicated management port and each instance
 * publishes that port in its Eureka metadata. Two servers model the two ports of
 * a node: the requests must go to the published management port, and to the
 * service port only when an instance publishes nothing usable.
 */
public class NodeServiceTest {

    private StubDiscoveryClient discoveryClient;
    private HttpServer servicePort;
    private HttpServer managementPort;
    private final AtomicInteger serviceHits = new AtomicInteger();
    private final AtomicInteger managementHits = new AtomicInteger();
    private volatile String mode = "up";
    private NodeService service;

    @Before
    public void setUp() throws Exception {
        discoveryClient = new StubDiscoveryClient();
        service = new NodeService();
        inject("discoveryClient", discoveryClient);
        inject("serviceUrlResolver", new FixedGatewayResolver());

        // both servers answer actuator requests: which one is probed is the point under test
        servicePort = start(serviceHits);
        managementPort = start(managementHits);
    }

    private HttpServer start(AtomicInteger hits) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            hits.incrementAndGet();
            new ActuatorHandler().handle(exchange);
        });
        server.start();
        return server;
    }

    @After
    public void tearDown() {
        if (servicePort != null) {
            servicePort.stop(0);
        }
        if (managementPort != null) {
            managementPort.stop(0);
        }
    }

    private class ActuatorHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) {
            try {
                String path = exchange.getRequestURI().getPath();
                byte[] body;
                if (path.endsWith("/actuator/health")) {
                    body = healthBody();
                } else {
                    body = metricBody(path);
                }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                if (body == null) {
                    exchange.sendResponseHeaders(204, -1);
                } else {
                    exchange.sendResponseHeaders(200, body.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(body);
                    }
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        private byte[] healthBody() {
            switch (mode) {
                case "down":
                    return json("{\"status\":\"DOWN\"}");
                case "nocontent":
                    return null;
                default:
                    return json("{\"status\":\"UP\"}");
            }
        }

        private byte[] metricBody(String path) {
            String value = null;
            switch (mode) {
                case "garbage":
                    value = "\"not-a-number\"";
                    break;
                case "empty":
                    return json("{\"measurements\":[]}");
                case "nocontent":
                    return null;
                case "zeromax":
                    if (path.endsWith("jvm.memory.used")) {
                        value = "40";
                    } else if (path.endsWith("jvm.memory.max")) {
                        value = "0";
                    } else if (path.endsWith("system.cpu.usage")) {
                        value = "0.7";
                    } else {
                        value = "0";
                    }
                    break;
                default:
                    if (path.endsWith("jvm.memory.used") || path.endsWith("disk.free")) {
                        value = "25";
                    } else if (path.endsWith("jvm.memory.max") || path.endsWith("disk.total")) {
                        value = "100";
                    } else if (path.endsWith("system.cpu.usage")) {
                        value = "0.5";
                    }
                    break;
            }
            if (value == null) {
                // a payload without a "measurements" key keeps the null-list branch honest
                return json("{}");
            }
            return json("{\"measurements\":[{\"statistic\":\"VALUE\",\"value\":" + value + "}]}");
        }
    }

    private static byte[] json(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // management port resolution
    // ------------------------------------------------------------------

    @Test
    public void managementPortIsReadFromTheEurekaMetadata() {
        assertEquals(18092, NodeService.managementPort(instance("datapoly-executor", "exec-1", "10.0.0.3", 8092,
                Collections.singletonMap(NodeService.MANAGEMENT_PORT_METADATA_KEY, "18092"))));
        // surrounding whitespace is tolerated
        assertEquals(18091, NodeService.managementPort(instance("datapoly-gateway", "gw-1", "10.0.0.4", 8091,
                Collections.singletonMap(NodeService.MANAGEMENT_PORT_METADATA_KEY, " 18091 "))));
    }

    @Test
    public void unusableMetadataFallsBackToTheServicePort() {
        // a node on the previous version publishes nothing: its actuator still answers on the service port
        assertEquals(8092, NodeService.managementPort(instance("datapoly-executor", "exec-1", "10.0.0.3", 8092,
                Collections.emptyMap())));
        for (String unusable : Arrays.asList("", "   ", "abc", "0", "-1", "70000", "8092x")) {
            assertEquals("metadata value [" + unusable + "]", 8092,
                    NodeService.managementPort(instance("datapoly-executor", "exec-1", "10.0.0.3", 8092,
                            Collections.singletonMap(NodeService.MANAGEMENT_PORT_METADATA_KEY, unusable))));
        }
    }

    @Test
    public void everyServicePublishesTheManagementPortUnderTheKeyThisServiceReads() throws Exception {
        // the key read above and the YAML of the three services are one contract
        Map<String, String> defaults = new HashMap<>();
        defaults.put("datapoly-manager", "18090");
        defaults.put("datapoly-gateway", "18091");
        defaults.put("datapoly-executor", "18092");
        for (Map.Entry<String, String> service : defaults.entrySet()) {
            String file = service.getKey() + "/src/main/resources/application.yaml";
            assertEquals(service.getKey() + " management.server.port",
                    "${DATAPOLY_MANAGEMENT_PORT:" + service.getValue() + "}",
                    String.valueOf(ConfigFiles.yaml(file).get("management.server.port")));
            assertEquals(service.getKey() + " published " + NodeService.MANAGEMENT_PORT_METADATA_KEY,
                    service.getValue(),
                    String.valueOf(ConfigFiles.resolvedYaml(file, ConfigFiles.noEnv())
                            .get("eureka.instance.metadata-map." + NodeService.MANAGEMENT_PORT_METADATA_KEY)));
        }
    }

    // ------------------------------------------------------------------
    // resolver delegation
    // ------------------------------------------------------------------

    @Test
    public void gatewayAddressAndApiPrefixDelegateToResolver() {
        assertEquals("http://gw.example.com:8091", service.getGatewayAddr());
        assertEquals("http://gw.example.com:8091/api/", service.getApiPrefix());
    }

    // ------------------------------------------------------------------
    // topology
    // ------------------------------------------------------------------

    @Test
    public void emptyServiceListYieldsNoNodes() {
        discoveryClient.services.clear();

        assertTrue(service.getNodesTopology().isEmpty());
    }

    @Test
    public void serviceWithoutInstancesIsSkipped() {
        discoveryClient.services.add("datapoly-manager");
        discoveryClient.instancesByService.put("datapoly-manager", Collections.emptyList());

        assertTrue(service.getNodesTopology().isEmpty());
    }

    @Test
    public void publishedManagementPortIsProbedAndTheServicePortIsLeftAlone() {
        registerInstance("datapoly-executor", "exec-1");

        List<TopologyNodeResponse> nodes = service.getNodesTopology();

        assertEquals(1, nodes.size());
        TopologyNodeResponse node = nodes.get(0);
        assertEquals("datapoly-executor", node.getServiceId());
        assertEquals("exec-1", node.getInstanceId());
        assertEquals("127.0.0.1", node.getHost());
        // the topology still reports the service port; only the probe target moved
        assertEquals(Integer.valueOf(servicePortPort()), node.getPort());
        // used 25 / max 100, cpu 0.5, (total 100 - free 25) / total 100
        assertEquals(Integer.valueOf(25), node.getMemory());
        assertEquals(Integer.valueOf(50), node.getCpu());
        assertEquals(Integer.valueOf(75), node.getDisk());
        assertEquals(NodeStatusEnum.normal, node.getStatus());
        // one health probe + five metric probes, all against the management port
        assertTrue("management port probes: " + managementHits.get(), managementHits.get() >= 6);
        assertEquals("the service port must not be probed once the management port is published", 0, serviceHits.get());
    }

    @Test
    public void instanceWithoutPublishedPortIsProbedOnItsServicePort() {
        // previous-version node: no metadata at all, actuator on the service port
        registerLegacyInstance("datapoly-manager", "mgr-1");

        TopologyNodeResponse node = service.getNodesTopology().get(0);

        assertEquals(NodeStatusEnum.normal, node.getStatus());
        assertEquals(Integer.valueOf(25), node.getMemory());
        assertEquals(Integer.valueOf(50), node.getCpu());
        assertEquals(Integer.valueOf(75), node.getDisk());
        assertTrue(serviceHits.get() >= 6);
        assertEquals(0, managementHits.get());
    }

    @Test
    public void unusablePublishedPortFallsBackToTheServicePort() {
        Map<String, String> metadata = new HashMap<>();
        metadata.put(NodeService.MANAGEMENT_PORT_METADATA_KEY, "not-a-port");
        discoveryClient.services.add("datapoly-manager");
        discoveryClient.instancesByService.put("datapoly-manager", Collections.singletonList(
                instance("datapoly-manager", "mgr-1", "127.0.0.1", servicePortPort(), metadata)));

        TopologyNodeResponse node = service.getNodesTopology().get(0);

        assertEquals(NodeStatusEnum.normal, node.getStatus());
        assertEquals(Integer.valueOf(25), node.getMemory());
        assertTrue(serviceHits.get() >= 6);
        assertEquals(0, managementHits.get());
    }

    @Test
    public void downHealthMarksTheNodeWarningButKeepsMetrics() {
        mode = "down";
        registerInstance("datapoly-gateway", "gw-1");

        TopologyNodeResponse node = service.getNodesTopology().get(0);

        assertEquals(NodeStatusEnum.warning, node.getStatus());
        assertEquals(Integer.valueOf(25), node.getMemory());
        assertEquals(Integer.valueOf(50), node.getCpu());
        assertEquals(Integer.valueOf(75), node.getDisk());
    }

    @Test
    public void nonNumericMeasurementValuesFallBackToZero() {
        mode = "garbage";
        registerInstance("datapoly-executor", "exec-1");

        TopologyNodeResponse node = service.getNodesTopology().get(0);

        assertEquals(NodeStatusEnum.normal, node.getStatus());
        assertEquals(Integer.valueOf(0), node.getMemory());
        assertEquals(Integer.valueOf(0), node.getCpu());
        assertEquals(Integer.valueOf(0), node.getDisk());
    }

    @Test
    public void emptyMeasurementListYieldsNullMetricAndZeroUsage() {
        mode = "empty";
        registerInstance("datapoly-executor", "exec-1");

        TopologyNodeResponse node = service.getNodesTopology().get(0);

        assertEquals(NodeStatusEnum.normal, node.getStatus());
        assertEquals(Integer.valueOf(0), node.getMemory());
        assertEquals(Integer.valueOf(0), node.getCpu());
        assertEquals(Integer.valueOf(0), node.getDisk());
    }

    @Test
    public void missingBodiesKeepTheNodeUsableWithZeros() {
        mode = "nocontent";
        registerInstance("datapoly-executor", "exec-1");

        TopologyNodeResponse node = service.getNodesTopology().get(0);

        // a 204 health answer is not "UP": the node is flagged warning
        assertEquals(NodeStatusEnum.warning, node.getStatus());
        assertEquals(Integer.valueOf(0), node.getMemory());
        assertEquals(Integer.valueOf(0), node.getCpu());
        assertEquals(Integer.valueOf(0), node.getDisk());
    }

    @Test
    public void zeroDenominatorIsReportedAsZeroUsage() {
        mode = "zeromax";
        registerInstance("datapoly-executor", "exec-1");

        TopologyNodeResponse node = service.getNodesTopology().get(0);

        assertEquals(NodeStatusEnum.normal, node.getStatus());
        assertEquals(Integer.valueOf(0), node.getMemory());
        assertEquals(Integer.valueOf(0), node.getDisk());
        // cpu usage comes from a plain ratio, not a denominator guard
        assertEquals(Integer.valueOf(70), node.getCpu());
    }

    @Test
    public void unreachableManagementPortIsReportedAsWarningWithZeroMetrics() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        // the service port itself answers fine: the node is still flagged, because the published
        // (dead) management port is the one probed — the service port is not a second attempt
        discoveryClient.services.add("datapoly-manager");
        Map<String, String> metadata = new HashMap<>();
        metadata.put(NodeService.MANAGEMENT_PORT_METADATA_KEY, String.valueOf(closedPort));
        discoveryClient.instancesByService.put("datapoly-manager",
                Collections.singletonList(instance("datapoly-manager", "mgr-1", "127.0.0.1", servicePortPort(), metadata)));

        TopologyNodeResponse node = service.getNodesTopology().get(0);

        assertEquals(NodeStatusEnum.warning, node.getStatus());
        assertEquals(Integer.valueOf(0), node.getMemory());
        assertEquals(Integer.valueOf(0), node.getCpu());
        assertEquals(Integer.valueOf(0), node.getDisk());
        assertEquals("mgr-1", node.getInstanceId());
        assertEquals(0, serviceHits.get());
    }

    @Test
    public void everyDiscoveredInstanceBecomesANode() {
        discoveryClient.services.addAll(Arrays.asList("datapoly-gateway", "datapoly-manager"));
        registerInstance("datapoly-gateway", "gw-1");
        registerInstance("datapoly-gateway", "gw-2");
        registerInstance("datapoly-manager", "mgr-1");

        List<TopologyNodeResponse> nodes = service.getNodesTopology();

        assertEquals(3, nodes.size());
        Set<String> instanceIds = new HashSet<>();
        for (TopologyNodeResponse node : nodes) {
            instanceIds.add(node.getServiceId() + "/" + node.getInstanceId());
            assertEquals(NodeStatusEnum.normal, node.getStatus());
        }
        assertEquals(new HashSet<>(Arrays.asList(
                "datapoly-gateway/gw-1", "datapoly-gateway/gw-2", "datapoly-manager/mgr-1")), instanceIds);
    }

    @Test
    public void mixedVersionClusterIsProbedOnTheRightPortPerInstance() {
        registerInstance("datapoly-executor", "exec-new");
        registerLegacyInstance("datapoly-executor", "exec-old");

        List<TopologyNodeResponse> nodes = service.getNodesTopology();

        assertEquals(2, nodes.size());
        for (TopologyNodeResponse node : nodes) {
            assertEquals(NodeStatusEnum.normal, node.getStatus());
            assertEquals(Integer.valueOf(25), node.getMemory());
        }
        // each instance was probed on exactly one port, its own
        assertTrue(managementHits.get() >= 6);
        assertTrue(serviceHits.get() >= 6);
    }

    // ------------------------------------------------------------------
    // fakes & helpers
    // ------------------------------------------------------------------

    private void addService(String serviceId) {
        if (!discoveryClient.services.contains(serviceId)) {
            discoveryClient.services.add(serviceId);
        }
    }

    private int servicePortPort() {
        return servicePort.getAddress().getPort();
    }

    private int managementPortPort() {
        return managementPort.getAddress().getPort();
    }

    /** A current-version instance: service port = the "service" server, management port published. */
    private void registerInstance(String serviceId, String instanceId) {
        Map<String, String> metadata = new HashMap<>();
        metadata.put(NodeService.MANAGEMENT_PORT_METADATA_KEY, String.valueOf(managementPortPort()));
        addService(serviceId);
        discoveryClient.instancesByService
                .computeIfAbsent(serviceId, key -> new ArrayList<>())
                .add(instance(serviceId, instanceId, "127.0.0.1", servicePortPort(), metadata));
    }

    /** A previous-version instance: no metadata, its actuator still lives on the service port. */
    private void registerLegacyInstance(String serviceId, String instanceId) {
        addService(serviceId);
        discoveryClient.instancesByService
                .computeIfAbsent(serviceId, key -> new ArrayList<>())
                .add(instance(serviceId, instanceId, "127.0.0.1", servicePortPort(), Collections.emptyMap()));
    }

    private void inject(String name, Object value) throws Exception {
        Field field = NodeService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private static ServiceInstance instance(String serviceId, String instanceId, String host, int port,
                                            Map<String, String> metadata) {
        Map<String, String> publishedMetadata = new HashMap<>(metadata);
        return new ServiceInstance() {
            @Override
            public String getServiceId() {
                return serviceId;
            }

            @Override
            public String getInstanceId() {
                return instanceId;
            }

            @Override
            public String getHost() {
                return host;
            }

            @Override
            public int getPort() {
                return port;
            }

            @Override
            public boolean isSecure() {
                return false;
            }

            @Override
            public URI getUri() {
                return URI.create("http://" + host + ":" + port);
            }

            @Override
            public Map<String, String> getMetadata() {
                return publishedMetadata;
            }
        };
    }

    private static final class StubDiscoveryClient implements DiscoveryClient {
        private final List<String> services = new ArrayList<>();
        private final Map<String, List<ServiceInstance>> instancesByService = new HashMap<>();

        @Override
        public String description() {
            return "stub";
        }

        @Override
        public List<ServiceInstance> getInstances(String serviceId) {
            return instancesByService.getOrDefault(serviceId, Collections.emptyList());
        }

        @Override
        public List<String> getServices() {
            return services;
        }
    }

    private static final class FixedGatewayResolver extends ServiceUrlResolver {
        @Override
        public String resolveGateway() {
            return "http://gw.example.com:8091";
        }

        @Override
        public String getGatewayApiPrefix() {
            return "http://gw.example.com:8091/api/";
        }
    }
}
