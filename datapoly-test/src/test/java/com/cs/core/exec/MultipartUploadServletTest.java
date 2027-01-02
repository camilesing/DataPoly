// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.cs.cache.CacheFactory;
import com.cs.common.enums.CacheKeyTypeEnum;
import com.cs.common.enums.DataTypeFormatEnum;
import com.cs.common.enums.ExecuteEngineEnum;
import com.cs.common.enums.HttpMethodEnum;
import com.cs.common.enums.NamingStrategyEnum;
import com.cs.common.enums.ParamLocationEnum;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.common.enums.ProductTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.exec.extractor.FormHttpRequestBodyExtractor;
import com.cs.core.exec.extractor.JsonHttpRequestBodyExtractor;
import com.cs.core.util.DataSourceUtils;
import com.cs.core.util.ResponseWriteUtils;
import com.cs.executor.config.ExecutorServletConfig;
import com.cs.executor.model.HttpApiServlet;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.testing.ReflectionTestSupport;
import com.cs.testing.fixtures.DataSources;
import com.cs.testing.fixtures.H2TestDatabase;
import com.cs.testing.fixtures.ItemParams;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * F3 on a real container. The servlet is registered the way the executor registers it — {@code ExecutorServletConfig}'s
 * own registration with the multipart configuration built from the {@code MultipartProperties} bean Spring's
 * {@code MultipartAutoConfiguration} provides in the executor too — and {@code ApiExecuteService} is a Spring bean
 * here, so its file limit comes from {@code datapoly.script.req.max-file-bytes} for real. The SQL engine runs on H2;
 * the gateway filters are stood in for by one filter that keeps what the request path depends on: the assignment
 * cache set per request and the {@code CommonException} → HTTP status mapping the real {@code AuthenticationFilter}
 * makes. Assertions: a multipart request reaches the script with its field as a parameter and its files through
 * {@code req.getFile}; a file over the script's limit, a file over the container's limit and a request over the
 * container's limit are answered 400 and run nothing.
 */
public class MultipartUploadServletTest {

    /** Far from the ids ApiExecuteServiceTest uses: the pools behind them are static state. */
    private static final long DS_ID = 91031L;
    private static final String SCRIPT = "return [name: name, size: req.getFile('f').bytes().length, count: req.getFiles('f').size()]";
    private static final String BOUNDARY = "dp-upload-boundary";

    private static ConfigurableApplicationContext application;
    private static int port;
    private static DataSourceEntity dataSource;
    private static ApiAssignmentEntity api;
    private static Level rootLevelBefore;

    @BeforeClass
    public static void start() throws Exception {
        port = freePort();
        rootLevelBefore = rootLogger().getLevel();
        // the driver directory laid out as the executor's: <base>/<type>/<version>/<jar>, the H2 jar standing in for MySQL's
        File driverDir = Files.createTempDirectory("dp-drivers").toFile();
        File jar = new File(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue("h2 must be on the test classpath as a jar: " + jar, jar.isFile());
        File versionDir = new File(new File(driverDir, ProductTypeEnum.MYSQL.getName()), "test");
        assertTrue(versionDir.mkdirs());
        Files.copy(jar.toPath(), new File(versionDir, jar.getName()).toPath());
        dataSource = DataSources.h2(DS_ID, "h2", H2TestDatabase.scratchDb("uploadServletDb"));
        api = ApiAssignmentEntity.builder()
                .id(1L).datasourceId(DS_ID).method(HttpMethodEnum.POST).path("x")
                .engine(ExecuteEngineEnum.SCRIPT).cacheKeyType(CacheKeyTypeEnum.NONE).open(false).commitId(5L)
                .namingStrategy(NamingStrategyEnum.CAMEL_CASE)
                .contextList(Collections.singletonList(new ApiContextEntity(SCRIPT)))
                .params(Collections.singletonList(
                        ItemParams.of("name", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_BODY, false, true)))
                .build();
        Map<DataTypeFormatEnum, String> responseFormat = new HashMap<>();
        responseFormat.put(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT, "true");
        api.setResponseFormat(responseFormat);

        application = new SpringApplicationBuilder(App.class)
                .web(WebApplicationType.SERVLET)
                .bannerMode(org.springframework.boot.Banner.Mode.OFF)
                .properties(
                        // nothing of the shipped configuration: a bare application with the settings under test
                        "spring.config.location=optional:classpath:/__no_configuration_here__/",
                        "spring.autoconfigure.exclude="
                                + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.hazelcast.HazelcastAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration",
                        "eureka.client.enabled=false",
                        "spring.cloud.discovery.enabled=false",
                        "spring.cloud.service-registry.auto-registration.enabled=false",
                        "spring.cloud.sentinel.enabled=false",
                        "spring.cloud.gateway.enabled=false",
                        "logging.level.root=WARN",
                        "server.port=" + port,
                        "datasource.driver.base-path=" + driverDir.getAbsolutePath(),
                        // the limits under test: the container's from Spring's multipart settings, the script's from its own key
                        "spring.servlet.multipart.max-file-size=4KB",
                        "spring.servlet.multipart.max-request-size=8KB",
                        "datapoly.script.req.max-file-bytes=1500"
                )
                .run();
        assertEquals(port, ((ServletWebServerApplicationContext) application).getWebServer().getPort());
        // the facts the executor's registration rests on: the multipart settings are a bean, and the servlet carries them
        MultipartProperties properties = application.getBean(MultipartProperties.class);
        ServletRegistrationBean<?> registration = application.getBean("apiServlet", ServletRegistrationBean.class);
        assertEquals(DataSize.ofKilobytes(4).toBytes(), registration.getMultipartConfig().getMaxFileSize());
        assertEquals(DataSize.ofKilobytes(8).toBytes(), registration.getMultipartConfig().getMaxRequestSize());
        assertEquals(1500L, (long) ReflectionTestSupport.fieldValue(application.getBean(ApiExecuteService.class), "maxFileBytes"));
        assertNotNull("MultipartProperties is what Spring provides in the executor as well", properties);
    }

    @AfterClass
    public static void stop() {
        if (application != null) {
            application.close();
        }
        DataSourceUtils.dropHikariDataSource(DS_ID);
        // Spring Boot reconfigured the JVM-wide Logback context (logging.level.root=WARN above) and closing the
        // context does not undo that: put the level back for every later test class in the JVM
        rootLogger().setLevel(rootLevelBefore);
    }

    @Test
    public void aMultipartRequestReachesTheScriptWithItsFieldAsAParameterAndItsFilesThroughReq() throws Exception {
        Answer answer = upload(field("name", "alice"), file("f", "a.csv", "text/csv", "x,y".getBytes(StandardCharsets.UTF_8)), file("f", "b.csv", "application/octet-stream", new byte[]{1, 2, 3}));
        assertEquals(answer.toString(), 200, answer.status);
        assertTrue(answer.toString(), answer.body.contains("\"name\":\"alice\""));
        assertTrue(answer.toString(), answer.body.contains("\"size\":3"));
        assertTrue(answer.toString(), answer.body.contains("\"count\":2"));
    }

    @Test
    public void aFileOverTheScriptsLimitIsA400BeforeTheScriptRuns() throws Exception {
        Answer answer = upload(field("name", "alice"), file("f", "big.bin", "application/octet-stream", new byte[1600]));
        assertEquals(answer.toString(), 400, answer.status);
        assertFalse("nothing ran: no answer of the script", answer.body.contains("alice"));
    }

    @Test
    public void aFileOverTheContainersLimitIsA400() throws Exception {
        // 5000 bytes: under the request limit, over the 4KB file limit — the container refuses while parsing
        Answer answer = upload(field("name", "alice"), file("f", "huge.bin", "application/octet-stream", new byte[5000]));
        assertEquals(answer.toString(), 400, answer.status);
        assertFalse("nothing ran: no answer of the script", answer.body.contains("alice"));
    }

    @Test
    public void aRequestOverTheContainersLimitIsA400() throws Exception {
        // three fields of 3000 bytes: every part under the file limit, the request over its 8KB
        Answer answer = upload(field("name", repeat(3000)), field("a", repeat(3000)), field("b", repeat(3000)));
        assertEquals(answer.toString(), 400, answer.status);
    }

    // ------------------------------------------------------------------ the application

    @org.springframework.boot.autoconfigure.EnableAutoConfiguration
    @Configuration(proxyBeanMethods = false)
    static class App {

        /**
         * Spring Security is on the classpath (the executor's starter), so Boot secures everything unless a chain says
         * otherwise; the real API path is guarded by AuthenticationFilter, which the stand-in below stands in for.
         */
        @Bean
        org.springframework.security.web.SecurityFilterChain openChain(org.springframework.security.config.annotation.web.builders.HttpSecurity http)
                throws Exception {
            http.csrf(org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer::disable)
                    .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
            return http.build();
        }

        /** The datasource row stands outside the bean lifecycle: the real DAO's own @Resource fields have no beans here. */
        @Bean
        static BeanFactoryPostProcessor dataSourceRow() {
            return beanFactory -> {
                ApiExecuteServiceTest.RecordingDataSourceDao dao = new ApiExecuteServiceTest.RecordingDataSourceDao(dataSource);
                beanFactory.registerSingleton("dataSourceDao", dao);
            };
        }

        /** The servlet as the executor registers it, built by the executor's own configuration. */
        @Bean
        ServletRegistrationBean<HttpApiServlet> apiServlet(ApiExecuteService apiExecuteService,
                                                            MultipartProperties multipartProperties) throws Exception {
            ExecutorServletConfig config = new ExecutorServletConfig();
            ReflectionTestSupport.setField(config, "printSqlLog", false);
            ReflectionTestSupport.setField(config, "multipartProperties", multipartProperties);
            return config.apiServletRegistrationBean(apiExecuteService);
        }

        /**
         * The request path's stand-in for the gateway filters: the assignment of /api/x set per request, the chain, and a
         * CommonException answered with its code's status — the mapping AuthenticationFilter.doAuthenticationFilter makes.
         */
        @Bean
        FilterRegistrationBean<Filter> standInFilter() {
            Filter filter = new Filter() {
                @Override
                public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                        throws IOException, jakarta.servlet.ServletException {
                    ((HttpServletResponse) response).setContentType("application/json");
                    ((HttpServletResponse) response).setCharacterEncoding("UTF-8");
                    try {
                        ApiAssignmentCache.set(api);
                        chain.doFilter(request, response);
                    } catch (CommonException e) {
                        ResponseWriteUtils.writeError((HttpServletResponse) response, e.getCode().getHttpStatus(),
                                e.getCode(), e.getMessage());
                    } finally {
                        ApiAssignmentCache.remove();
                    }
                }
            };
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
            registration.addUrlPatterns("/api/*");
            registration.setOrder(2);
            return registration;
        }

        @Bean
        ApiExecuteService apiExecuteService() {
            return new ApiExecuteService();
        }

        @Bean
        CacheFactory cacheFactory() {
            return new ApiExecuteServiceTest.FakeCacheFactory();
        }

        @Bean
        ExecutorMetadataCache executorMetadataCache() {
            return new ExecutorMetadataCache();
        }

        /** Loads the driver directory on ApplicationReadyEvent, as in the executor: the layout is the real one. */
        @Bean
        DriverLoadService driverLoadService() {
            return new DriverLoadService();
        }

        @Bean
        JsonHttpRequestBodyExtractor jsonHttpRequestBodyExtractor() {
            return new JsonHttpRequestBodyExtractor();
        }

        @Bean
        FormHttpRequestBodyExtractor formHttpRequestBodyExtractor() {
            return new FormHttpRequestBodyExtractor();
        }
    }

    // ------------------------------------------------------------------ HTTP

    private static final class Answer {
        final int status;
        final String body;

        Answer(int status, String body) {
            this.status = status;
            this.body = body;
        }

        @Override
        public String toString() {
            return status + " " + body;
        }
    }

    /** POSTs the parts as one multipart/form-data body to the API. */
    private static Answer upload(byte[]... parts) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/x"))
                .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipart(parts)))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Answer(response.statusCode(), response.body());
    }

    private static byte[] multipart(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(("--" + BOUNDARY + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(part);
        }
        out.write(("--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static byte[] field(String name, String value) throws IOException {
        return ("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] file(String name, String filename, String contentType, byte[] content) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("Content-Disposition: form-data; name=\"" + name + "\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(content);
        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static String repeat(int length) {
        return String.join("", Collections.nCopies(length, "a"));
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress("127.0.0.1", 0));
            return socket.getLocalPort();
        }
    }

    private static Logger rootLogger() {
        return (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    }
}
