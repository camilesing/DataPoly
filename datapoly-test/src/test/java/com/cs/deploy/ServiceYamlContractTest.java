// Use of this source code is governed by a BSD-style license
package com.cs.deploy;

import org.junit.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/**
 * Deployment contracts that live in configuration files rather than in code. Each of them was a
 * reviewed decision about the three services; these tests keep a later edit from silently undoing
 * one of them (a re-added dead key, a probe moved back to the service port, an empty CORS list ...).
 */
public class ServiceYamlContractTest {

    private static final List<String> SERVICES = Arrays.asList("datapoly-manager", "datapoly-gateway", "datapoly-executor");
    private static final String GATEWAY = ConfigFiles.applicationYaml("datapoly-gateway");
    private static final String MANAGER = ConfigFiles.applicationYaml("datapoly-manager");
    private static final String COMPOSE = "build-docker/install/docker-compose.yml";
    private static final String COMPOSE_MACOS = "build-docker/install/docker-compose.macos.yaml";

    /** An environment-driven setting of the JDBC URL: flag, variable name and its default. */
    private static final Pattern ENVIRONMENT_DRIVEN_FLAG =
            Pattern.compile("[?&]([A-Za-z]+)=\\$\\{([A-Z_]+):([^}]*)\\}");

    private static final Pattern SERVICE_PORT_PROBE = Pattern.compile(":809[012]/actuator");

    // ------------------------------------------------------------------
    // meta-store JDBC URL
    // ------------------------------------------------------------------

    @Test
    public void metaStoreUrlHasNoMultiQueriesAndKeepsItsOtherFlags() throws IOException {
        for (String service : SERVICES) {
            String url = raw(service, "spring.datasource.url");

            // one injection must not be able to run a stack of statements
            assertFalse(service + ": " + url, url.contains("allowMultiQueries"));

            // everything else is untouched, and without the variables the URL is the one shipped so far
            assertEquals(service,
                    "jdbc:mysql://db:3306/meta?createDatabaseIfNotExist=true&useUnicode=true&characterEncoding=UTF8"
                            + "&autoReconnect=true&useSSL=false&failOverReadOnly=false&connectTimeout=30000"
                            + "&serverTimezone=Asia/Shanghai",
                    resolvedUrl(service, ConfigFiles.noEnv()));
        }
    }

    @Test
    public void sslAndServerTimezoneFollowTheEnvironmentAndDefaultToTodaysValues() throws IOException {
        for (String service : SERVICES) {
            String url = raw(service, "spring.datasource.url");

            assertEquals(service + " useSSL variable", "MYSQLDB_USE_SSL", flagVariable(url, "useSSL"));
            assertEquals(service + " useSSL default", "false", flagDefault(url, "useSSL"));
            assertEquals(service + " serverTimezone variable", "MYSQLDB_SERVER_TIMEZONE",
                    flagVariable(url, "serverTimezone"));
            assertEquals(service + " serverTimezone default", "Asia/Shanghai", flagDefault(url, "serverTimezone"));

            String other = resolvedUrl(service,
                    ConfigFiles.env("MYSQLDB_USE_SSL", "true", "MYSQLDB_SERVER_TIMEZONE", "UTC"));
            assertTrue(other, other.contains("&useSSL=true&"));
            assertTrue(other, other.endsWith("&serverTimezone=UTC"));
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static String raw(String service, String key) throws IOException {
        Object value = ConfigFiles.yaml(service + "/src/main/resources/application-mysql.yaml").get(key);
        assertNotNull(service + " has no " + key, value);
        return String.valueOf(value);
    }

    /** The JDBC URL with every placeholder resolved against the given variables (host, port and name filled in). */
    private static String resolvedUrl(String service, Map<String, Object> variables) throws IOException {
        Map<String, Object> all = new LinkedHashMap<>(variables);
        all.put("MYSQLDB_HOST", "db");
        all.put("MYSQLDB_PORT", "3306");
        all.put("MYSQLDB_NAME", "meta");
        return String.valueOf(ConfigFiles
                .resolvedYaml(service + "/src/main/resources/application-mysql.yaml", all).get("spring.datasource.url"));
    }

    private static String flagVariable(String url, String flag) {
        Matcher matcher = ENVIRONMENT_DRIVEN_FLAG.matcher(url);
        while (matcher.find()) {
            if (flag.equals(matcher.group(1))) {
                return matcher.group(2);
            }
        }
        throw new AssertionError(url + ": " + flag + " is not driven by an environment variable");
    }

    private static String flagDefault(String url, String flag) {
        Matcher matcher = ENVIRONMENT_DRIVEN_FLAG.matcher(url);
        while (matcher.find()) {
            if (flag.equals(matcher.group(1))) {
                return matcher.group(3);
            }
        }
        throw new AssertionError(url + ": " + flag + " is not driven by an environment variable");
    }

    private static Map<?, ?> yamlMap(String moduleRelativePath) throws IOException {
        try (InputStream in = Files.newInputStream(ConfigFiles.repoFile(moduleRelativePath))) {
            return new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
        }
    }

    /** A YAML list the way Spring Boot loads it: one indexed key per element. */
    private static List<Object> list(Map<String, Object> flattened, String key) {
        List<Object> values = new ArrayList<>();
        for (int index = 0; ; index++) {
            String prefix = key + "[" + index + "]";
            Map<String, Object> element = new LinkedHashMap<>();
            boolean found = false;
            for (Map.Entry<String, Object> entry : flattened.entrySet()) {
                if (entry.getKey().equals(prefix)) {
                    values.add(String.valueOf(entry.getValue()));
                    found = true;
                } else if (entry.getKey().startsWith(prefix + ".")) {
                    element.put(entry.getKey().substring(prefix.length() + 1), entry.getValue());
                    found = true;
                }
            }
            if (!found) {
                return values;
            }
            if (!element.isEmpty()) {
                values.add(element);
            }
        }
    }

    private static Map<?, ?> map(Object value) {
        return (Map<?, ?>) value;
    }

    private static List<?> list(Object value) {
        return (List<?>) value;
    }
}
