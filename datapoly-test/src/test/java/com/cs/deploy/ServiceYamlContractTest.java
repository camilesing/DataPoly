// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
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
    // management port
    // ------------------------------------------------------------------

    @Test
    public void eachServiceOwnsADistinctManagementPortAndPublishesItWithItsEurekaInstance() throws IOException {
        Map<String, String> defaults = new LinkedHashMap<>();
        defaults.put("datapoly-manager", "18090");
        defaults.put("datapoly-gateway", "18091");
        defaults.put("datapoly-executor", "18092");

        for (String service : SERVICES) {
            String file = ConfigFiles.applicationYaml(service);
            String expected = defaults.get(service);
            Map<String, Object> yaml = ConfigFiles.yaml(file);

            assertEquals(service + " management.server.port", "${DATAPOLY_MANAGEMENT_PORT:" + expected + "}",
                    String.valueOf(yaml.get("management.server.port")));
            // the topology page reads the metrics; nothing beyond health and info is exposed
            assertEquals(service + " exposure", "health,info,metrics",
                    yaml.get("management.endpoints.web.exposure.include"));
            // the published port references the setting itself: an override moves both together
            assertEquals(service + " published management port", "${management.server.port}",
                    String.valueOf(yaml.get("eureka.instance.metadata-map.management.port")));

            Map<String, Object> byDefault = ConfigFiles.resolvedYaml(file, ConfigFiles.noEnv());
            assertEquals(service + " default port", expected,
                    String.valueOf(byDefault.get("eureka.instance.metadata-map.management.port")));

            Map<String, Object> overridden = ConfigFiles.resolvedYaml(file, ConfigFiles.env("DATAPOLY_MANAGEMENT_PORT", "19099"));
            assertEquals(service + " overridden port", "19099", String.valueOf(overridden.get("management.server.port")));
            assertEquals(service + " overridden published port", "19099",
                    String.valueOf(overridden.get("eureka.instance.metadata-map.management.port")));
        }
        // the three JVMs of a single-host or devcontainer deployment must not clash
        assertEquals(3, new HashSet<>(defaults.values()).size());
    }

    // ------------------------------------------------------------------
    // dead configuration removed
    // ------------------------------------------------------------------

    @Test
    public void gatewayKeepsOnlyConfigurationItsContextReads() throws IOException {
        Map<String, Object> yaml = ConfigFiles.yaml(GATEWAY);

        // the Eureka dashboard is switched off on the manager: forwarding /dashboard/** is a permanent 404
        List<String> ids = new ArrayList<>();
        List<String> predicates = new ArrayList<>();
        for (Object route : list(yaml, "spring.cloud.gateway.routes")) {
            Map<?, ?> routeMap = (Map<?, ?>) route;
            ids.add(String.valueOf(routeMap.get("id")));
            predicates.add(String.valueOf(routeMap.get("predicates[0]")));
        }
        assertEquals("the live routes", Arrays.asList("api_executor_route", "api_token_executor_route",
                "api_doc_executor_route", "user_manager_route", "manager_route", "manager_ui_route"), ids);
        assertFalse(predicates.toString(), predicates.toString().contains("/dashboard/**"));

        // datapoly.datasource.* and datapoly.cache.* have no reader in the gateway context, and mybatis.* has
        // no reader anywhere: the SqlSessionFactory is the MyBatis-Plus one, which binds mybatis-plus.* only
        for (String key : yaml.keySet()) {
            assertFalse("dead key is back: " + key,
                    key.startsWith("datapoly.datasource.") || key.startsWith("datapoly.cache.")
                            || key.startsWith("mybatis."));
        }

        // ... while everything that is read is still there
        for (String key : Arrays.asList("mybatis-plus.configuration.map-underscore-to-camel-case",
                "datapoly.gateway.token-rate-limit-per-minute", "datapoly.gateway.firewall.retry-backoff-millis",
                "eureka.client.service-url.defaultZone", "eureka.instance.metadata-map.management.port", "logging.config")) {
            assertTrue("live key is gone: " + key, yaml.containsKey(key));
        }
        assertEquals(Arrays.asList("RemoveRequestHeader=X-DATAPOLY-Gateway-Token",
                "AddRequestHeader=X-DATAPOLY-Gateway-Token, ${DATAPOLY_GATEWAY_TOKEN:UNSET}"),
                list(yaml, "spring.cloud.gateway.default-filters"));
        // CORS is off until origins are configured (GatewayCorsDefaultTest runs the requests)
        Map<String, Object> resolved = ConfigFiles.resolvedYaml(GATEWAY, ConfigFiles.noEnv());
        assertEquals("${DATAPOLY_CORS_ALLOWED_ORIGINS:}", ConfigFiles.yaml(GATEWAY)
                .get("spring.cloud.gateway.globalcors.cors-configurations[/**].allowed-origins"));
        assertEquals("no origin is allowed by default", "",
                resolved.get("spring.cloud.gateway.globalcors.cors-configurations[/**].allowed-origins"));
        assertEquals("*", resolved.get("spring.cloud.gateway.globalcors.cors-configurations[/**].allowed-methods"));
    }

    @Test
    public void executorKeepsCorsOffUntilOriginsAreConfigured() throws IOException {
        Map<String, Object> yaml = ConfigFiles.yaml(ConfigFiles.applicationYaml("datapoly-executor"));
        // the round-one decision (CORS off by default) had reached the manager and the gateway only; the
        // executor kept `*`, open to every page a browser on a trusted network had loaded
        assertEquals("${DATAPOLY_CORS_ALLOWED_ORIGINS:}", String.valueOf(yaml.get("datapoly.cors.allowed-origins")));
        assertEquals("no origin is allowed by default", "",
                ConfigFiles.resolvedYaml(ConfigFiles.applicationYaml("datapoly-executor"), ConfigFiles.noEnv())
                        .get("datapoly.cors.allowed-origins"));
    }

    @Test
    public void managerDropsTheNeverAppliedStaticPathPatternAndCarriesTheNewSecurityKeys() throws IOException {
        Map<String, Object> yaml = ConfigFiles.yaml(MANAGER);

        // @EnableWebMvc on McpServerConfiguration makes Boot's WebMvcAutoConfiguration back off: the key
        // was never applied; the built-in UI is served by ManagerWebConfiguration
        assertFalse("spring.mvc.* is dead in the manager", yaml.containsKey("spring.mvc.static-path-pattern"));

        assertEquals("${DATAPOLY_TRUSTED_PROXY_CIDRS:}", String.valueOf(yaml.get("datapoly.security.trusted-proxy-cidrs")));
        assertEquals("${DATAPOLY_SECURITY_LOGIN_TOKEN_TTL_SECONDS:604800}",
                String.valueOf(yaml.get("datapoly.security.login-token-ttl-seconds")));
        // CORS is off until origins are configured
        assertEquals("${DATAPOLY_CORS_ALLOWED_ORIGINS:}", String.valueOf(yaml.get("datapoly.cors.allowed-origins")));
    }

    // ------------------------------------------------------------------
    // probes and network exposure
    // ------------------------------------------------------------------

    @Test
    public void composeProbesTheManagementPortAndNeverPublishesIt() throws IOException {
        Map<?, ?> services = map(yamlMap(COMPOSE).get("services"));

        String[][] expectations = {{"manager", "18090"}, {"executor", "18092"}, {"gateway", "18091"}};
        for (String[] expectation : expectations) {
            String command = list(map(map(services.get(expectation[0])).get("healthcheck")).get("test")).toString();
            assertTrue(expectation[0] + " healthcheck: " + command,
                    command.contains("http://localhost:" + expectation[1] + "/actuator/health"));
            assertFalse(expectation[0] + " still probes its service port: " + command,
                    SERVICE_PORT_PROBE.matcher(command).find());
            // the management context has no source filter: the gateway token header is not needed
            assertFalse(expectation[0] + " healthcheck still sends the gateway token: " + command,
                    command.contains("X-DATAPOLY-Gateway-Token"));
        }

        // only the gateway publishes a port, and it is 8091 — never a management port
        for (Map.Entry<?, ?> entry : services.entrySet()) {
            Object ports = map(entry.getValue()).get("ports");
            if ("gateway".equals(entry.getKey())) {
                assertEquals(Arrays.asList("8091:8091"), ports);
            } else {
                assertNull(entry.getKey() + " must not publish ports: " + ports, ports);
            }
            if (ports != null) {
                for (Object mapping : list(ports)) {
                    assertFalse("management port published: " + mapping, String.valueOf(mapping).contains("1809"));
                }
            }
        }
    }

    @Test
    public void managerTrustsTheClientIpHeaderOnlyFromTheComposeSubnet() throws IOException {
        String[][] files = {{COMPOSE, "172.28.0.0/24"}, {COMPOSE_MACOS, "172.32.0.0/24"}};
        for (String[] file : files) {
            Map<?, ?> document = yamlMap(file[0]);
            Object setting = map(map(map(document.get("services")).get("manager")).get("environment"))
                    .get("DATAPOLY_TRUSTED_PROXY_CIDRS");
            Object subnet = map(list(map(map(map(document.get("networks")).get("datapoly-net")).get("ipam"))
                    .get("config")).get(0)).get("subnet");

            // the gateway reaches the manager inside that network, so its address is what the manager sees
            assertEquals(file[0] + " trusted proxy networks", "${DATAPOLY_TRUSTED_PROXY_CIDRS:-" + file[1] + "}",
                    String.valueOf(setting));
            assertEquals(file[0] + " subnet", file[1], String.valueOf(subnet));
        }
    }

    @Test
    public void composeForwardsTheCorsWhitelistAndJavaOpts() throws IOException {
        Map<?, ?> services = map(yamlMap(COMPOSE).get("services"));
        for (String service : Arrays.asList("manager", "gateway")) {
            Map<?, ?> environment = map(map(services.get(service)).get("environment"));
            assertEquals(service + " CORS (empty = disabled)", "${DATAPOLY_CORS_ALLOWED_ORIGINS:-}",
                    String.valueOf(environment.get("DATAPOLY_CORS_ALLOWED_ORIGINS")));
        }
        for (String service : Arrays.asList("manager", "executor", "gateway")) {
            Map<?, ?> environment = map(map(services.get(service)).get("environment"));
            assertEquals(service + " JAVA_OPTS", "${JAVA_OPTS:-}", String.valueOf(environment.get("JAVA_OPTS")));
        }
    }

    @Test
    public void imageHealthchecksTargetTheManagementPortAndItIsNotExposed() throws IOException {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("build-docker/datapoly/Dockerfile-manager", "18090");
        expected.put("build-docker/datapoly/Dockerfile-gateway", "18091");
        expected.put("build-docker/datapoly/Dockerfile-executor", "18092");
        expected.put("Dockerfile", "18090");
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            String dockerfile = ConfigFiles.read(entry.getKey());
            assertTrue(entry.getKey(), dockerfile.contains("/actuator/health"));
            // follows DATAPOLY_MANAGEMENT_PORT, falling back to the default of that service
            assertTrue(entry.getKey(), dockerfile.contains("DATAPOLY_MANAGEMENT_PORT:-" + entry.getValue() + "}"));
            assertFalse(entry.getKey() + " still probes a service port",
                    SERVICE_PORT_PROBE.matcher(dockerfile).find());
            for (String line : dockerfile.split("\n")) {
                if (line.startsWith("EXPOSE")) {
                    // docker run -P publishes every EXPOSEd port to the host
                    assertFalse(entry.getKey() + " exposes the management port: " + line, line.contains("1809"));
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // JAVA_OPTS
    // ------------------------------------------------------------------

    @Test
    public void launchersTreatJavaOptsAsAReplacementAndNeverQuoteItAsAWhole() throws IOException {
        String[][] shell = {
                {"datapoly-dist/src/main/assembly/bin/datapolyctl.sh", "-XX:+DisableExplicitGC -Djava.awt.headless"},
                {"build-docker/datapoly/datapoly-release/bin/datapolyctl.sh",
                        "-XX:+DisableExplicitGC -XX:+PerfDisableSharedMem -Djava.awt.headless"}};
        for (String[] script : shell) {
            String text = ConfigFiles.read(script[0]);
            // unset or empty keeps the built-in flags; anything else replaces them
            assertTrue(script[0], text.contains("if [ -n \"${JAVA_OPTS:-}\" ]; then\n  JVMFLAGS=\"$JAVA_OPTS\"\nelse\n"
                    + "  JVMFLAGS=\"-server -Xms4096m -Xmx4096m -Xmn1024m " + script[1]));
            // quoted as a whole, every flag would arrive as one single argument: the java command
            // lines must keep the bare, unquoted expansion
            List<String> invocations = new ArrayList<>();
            for (String line : text.split("\n")) {
                if (line.contains("-cp \"$CLASSPATH\"")) {
                    invocations.add(line);
                    assertTrue(script[0] + ": " + line, line.contains(" $JVMFLAGS \"$APP_MAIN_CLASS\""));
                }
            }
            assertEquals(script[0] + " must start the JVM exactly once", 1, invocations.size());
        }
        for (String module : Arrays.asList("manager", "executor", "gateway")) {
            String text = ConfigFiles.read("datapoly-dist/src/main/assembly/bin/" + module + "_startup.cmd");
            assertTrue(module, text.contains("if not defined JAVA_OPTS set \"JAVA_OPTS=-server -Xms4096m -Xmx4096m -Xmn1024m "));
            assertFalse(module, text.contains("\"%JAVA_OPTS%\""));
            // the suggested debugger port shares the JVM with the management port: it must not be one of them
            assertFalse(module + " suggests 1809x as debugger port", text.contains("address=1809"));
        }
    }

    // ------------------------------------------------------------------
    // CI
    // ------------------------------------------------------------------

    @Test
    public void ciRunsTheFrontEndNextToTheUnchangedMavenJob() throws IOException {
        String workflow = ConfigFiles.read(".github/workflows/ci.yml");
        // The Maven step is wrapped in a one-shot retry for a throttled Maven Central download (429/503), so its command
        // is spelled on one line, twice: the first run and the retry. Every mvn line must be the documented CI command,
        // so neither the step nor its retry can quietly run something else.
        String ciCommand = "mvn -B -ntp test -pl datapoly-test -am";
        List<String> mavenLines = new ArrayList<>();
        for (String line : workflow.split("\n")) {
            if (line.trim().startsWith("mvn ")) {
                mavenLines.add(line.trim().replaceFirst(" 2>&1.*$", ""));
            }
        }
        assertEquals("ci.yml: the Maven step and its retry run exactly the documented CI command",
                Arrays.asList(ciCommand, ciCommand), mavenLines);
        for (String step : Arrays.asList("node-version: '24'", "run: npm ci", "run: npx vitest run",
                "run: npm run build", "cache: npm")) {
            assertTrue("missing in ci.yml: " + step, workflow.contains(step));
        }
    }

    @Test
    public void ciRetriesOnlyOnAFailedDependencyDownload() throws IOException {
        String workflow = ConfigFiles.read(".github/workflows/ci.yml");
        Matcher grep = Pattern.compile("grep -q -E '([^']+)' mvn\\.log").matcher(workflow);
        assertTrue("ci.yml: the Maven step no longer greps its log before it retries", grep.find());
        Pattern condition = Pattern.compile(grep.group(1));
        // A failing test can print this very file into the Maven log (this class used to on a mismatch), so the condition
        // must not be satisfied by the workflow's own text: on 2026-12-20 the bare phrase was the grep spelled out here,
        // and a plain test failure ran the whole suite a second time.
        assertFalse("ci.yml: the retry condition is satisfied by the workflow's own text: " + condition,
                condition.matcher(workflow).find());
        // Nor by a status code on its own: that is application output, not a download. The line Maven prints when Central
        // refuses a download carries the artifact and the repository, and that is what the retry is keyed on.
        assertFalse("ci.yml: the retry condition is satisfied by a status code alone: " + condition,
                condition.matcher("java.lang.RuntimeException: Unexpected status code: 503").find());
        assertTrue("ci.yml: the retry condition misses a download that Central refused: " + condition,
                condition.matcher("[ERROR] Non-resolvable import POM: The following artifacts could not be resolved: "
                        + "org.springframework.boot:spring-boot-dependencies:pom:3.5.16 (absent): Could not transfer "
                        + "artifact org.springframework.boot:spring-boot-dependencies:pom:3.5.16 from/to central "
                        + "(https://repo.maven.apache.org/maven2): status code: 429, reason phrase: Too Many Requests (429)")
                        .find());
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
