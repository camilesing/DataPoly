// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.deploy;

import com.netflix.appinfo.InstanceInfo;
import org.junit.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.cloud.commons.util.InetUtils;
import org.springframework.cloud.commons.util.InetUtilsProperties;
import org.springframework.cloud.netflix.eureka.EurekaInstanceConfigBean;
import org.springframework.cloud.netflix.eureka.InstanceInfoFactory;
import org.springframework.core.env.ConfigurableEnvironment;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * The manager's topology page finds the actuator of every node through the {@code management.port}
 * entry of its Eureka registration ({@code NodeService}). This is the producing side: the three
 * services' application.yaml must really put the effective management port there, with the dotted
 * key intact and following every way the port can be overridden.
 */
public class ManagementPortEurekaMetadataTest {

    private static final Map<String, String> DEFAULTS = new LinkedHashMap<>();

    static {
        DEFAULTS.put("datapoly-manager", "18090");
        DEFAULTS.put("datapoly-gateway", "18091");
        DEFAULTS.put("datapoly-executor", "18092");
    }

    @Test
    public void eachServiceRegistersItsManagementPortInItsEurekaMetadata() throws IOException {
        for (Map.Entry<String, String> service : DEFAULTS.entrySet()) {
            assertEquals(service.getKey() + " registers", service.getValue(),
                    registered(service.getKey(), ConfigFiles.noEnv()).getMetadata().get("management.port"));
        }
    }

    @Test
    public void anOverrideMovesTheRegisteredPortWithIt() throws IOException {
        for (String service : DEFAULTS.keySet()) {
            assertEquals(service + " DATAPOLY_MANAGEMENT_PORT", "19099",
                    registered(service, ConfigFiles.env("DATAPOLY_MANAGEMENT_PORT", "19099"))
                            .getMetadata().get("management.port"));
            // Boot's own environment variable for the very same setting is honoured just the same
            assertEquals(service + " MANAGEMENT_SERVER_PORT", "19199",
                    registered(service, ConfigFiles.env("MANAGEMENT_SERVER_PORT", "19199"))
                            .getMetadata().get("management.port"));
        }
    }

    /**
     * What registration does with the shipped YAML: the instance configuration bean is created,
     * {@code @ConfigurationProperties("eureka.instance")} is bound onto it, and the InstanceInfo that
     * is sent to the registry is built from it.
     */
    private static InstanceInfo registered(String service, Map<String, Object> variables) throws IOException {
        Map<String, Object> all = new HashMap<>(variables);
        all.put("MANAGER_HOST", "127.0.0.1");
        all.put("MANAGER_PORT", "8090");
        ConfigurableEnvironment environment = ConfigFiles.isolatedEnvironment(
                ConfigFiles.yamlPropertySource(ConfigFiles.applicationYaml(service)), all);

        EurekaInstanceConfigBean config = new EurekaInstanceConfigBean(new InetUtils(new InetUtilsProperties()));
        Binder.get(environment).bind("eureka.instance", Bindable.ofInstance(config));
        return new InstanceInfoFactory().create(config);
    }
}
