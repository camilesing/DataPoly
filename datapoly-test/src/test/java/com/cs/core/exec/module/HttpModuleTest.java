// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import org.junit.*;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Script-facing {@code http} module against a minimal loopback HTTP server: builder state
 * (params/data/headers/body/content type), the GET/POST/PUT/DELETE entry points, response
 * type expectations, query-string assembly rules, error-status propagation, the per-request timeouts
 * (a slow loopback answer) and HTTP Basic authentication. The module is intentionally not a Spring bean; each
 * instance is per-execution state.
 */
public class HttpModuleTest {

    /** Captured request line, headers and body of one incoming request. */
    static final class Captured {
        String method;
        String target; // path + query string
        final Map<String, String> headers = new LinkedHashMap<>();
        String body = "";
    }

    /** Single-connection-at-a-time loopback HTTP/1.1 server with canned responses. */
    static final class LocalHttpServer implements Closeable {
        private final ServerSocket serverSocket;
        private final Thread acceptor;
        private final List<Captured> requests = new CopyOnWriteArrayList<>();
        volatile String status = "200 OK";
        volatile String contentType = "text/plain; charset=UTF-8";
        volatile byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
        /** Milliseconds the server waits before it answers; a read timeout shorter than this must trip. */
        volatile long responseDelayMs;

        LocalHttpServer() throws IOException {
            serverSocket = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
            acceptor = new Thread(this::acceptLoop, "http-module-test-server");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        String url() {
            return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/svc";
        }

        List<Captured> requests() {
            return requests;
        }

        private void acceptLoop() {
            while (!serverSocket.isClosed()) {
                try (Socket socket = serverSocket.accept()) {
                    handle(socket);
                } catch (SocketException e) {
                    if (serverSocket.isClosed()) {
                        return; // closed by close()
                    }
                    // a client that gave up on a request (a read timeout): its connection is dead, the server is not
                } catch (IOException e) {
                    // tolerate client-side aborts
                }
            }
        }

        private void handle(Socket socket) throws IOException {
            socket.setSoTimeout(10000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            Captured captured = new Captured();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            captured.method = parts[0];
            captured.target = parts.length > 1 ? parts[1] : "";
            int contentLength = 0;
            boolean chunked = false;
            String line;
            while (null != (line = readLine(in)) && !line.isEmpty()) {
                int idx = line.indexOf(':');
                if (idx > 0) {
                    captured.headers.put(line.substring(0, idx).trim().toLowerCase(),
                            line.substring(idx + 1).trim());
                }
                String lower = line.toLowerCase();
                if (lower.startsWith("content-length:")) {
                    contentLength = Integer.parseInt(line.substring(15).trim());
                } else if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) {
                    chunked = true;
                }
            }
            if (chunked) {
                captured.body = readChunked(in);
            } else if (contentLength > 0) {
                byte[] bodyBytes = new byte[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = in.read(bodyBytes, read, contentLength - read);
                    if (n < 0) {
                        break;
                    }
                    read += n;
                }
                captured.body = new String(bodyBytes, 0, read, StandardCharsets.UTF_8);
            }
            requests.add(captured);
            byte[] payload = body;
            if (responseDelayMs > 0) {
                try {
                    Thread.sleep(responseDelayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            OutputStream out = socket.getOutputStream();
            String head = "HTTP/1.1 " + status + "\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + payload.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.US_ASCII));
            out.write(payload);
            out.flush();
        }

        /** Minimal chunked-transfer decoding: hex size CRLF data CRLF, terminated by a zero chunk. */
        private static String readChunked(InputStream in) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in);
                if (null == sizeLine || sizeLine.isEmpty()) {
                    break;
                }
                int semi = sizeLine.indexOf(';');
                int size = Integer.parseInt(semi < 0 ? sizeLine.trim() : sizeLine.substring(0, semi).trim(), 16);
                if (0 == size) {
                    break;
                }
                byte[] chunk = new byte[size];
                int read = 0;
                while (read < size) {
                    int n = in.read(chunk, read, size - read);
                    if (n < 0) {
                        break;
                    }
                    read += n;
                }
                out.write(chunk, 0, read);
                readLine(in); // trailing CRLF after each chunk
            }
            return out.toString(StandardCharsets.UTF_8);
        }

        private static String readLine(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            int b;
            while (-1 != (b = in.read())) {
                if (b == '\n') {
                    int len = sb.length();
                    if (len > 0 && sb.charAt(len - 1) == '\r') {
                        sb.setLength(len - 1);
                    }
                    return sb.toString();
                }
                sb.append((char) b);
            }
            return sb.length() == 0 ? null : sb.toString();
        }

        @Override
        public void close() throws IOException {
            serverSocket.close();
        }
    }

    private LocalHttpServer server;

    @Before
    public void setUp() throws IOException {
        server = new LocalHttpServer();
    }

    @After
    public void tearDown() throws IOException {
        if (null != server) {
            server.close();
        }
    }

    @Test
    public void varModuleNameIsHttp() {
        Assert.assertEquals("http", new HttpModule().getVarModuleName());
    }

    @Test
    public void getBuildsQueryStringAndSendsHeaders() {
        ResponseEntity<?> entity = new HttpModule(server.url())
                .param("a", 1)
                .param("b", "xy")
                .header("X-Trace", "t1")
                .expectString()
                .get();
        Assert.assertEquals(200, entity.getStatusCodeValue());
        Assert.assertEquals("ok", entity.getBody());
        Captured captured = server.requests().get(0);
        Assert.assertEquals("GET", captured.method);
        Assert.assertTrue("query string must carry both params: " + captured.target,
                captured.target.endsWith("/svc?a=1&b=xy"));
        Assert.assertEquals("t1", captured.headers.get("x-trace"));
    }

    @Test
    public void urlConstructorAndConnectTargetTheSameAddress() {
        // the http module of a script run is one shared instance: connect() has to hand out a fresh
        // per-request module, never retarget its receiver (comparing against yet another new instance
        // said nothing about connect at all)
        HttpModule shared = new HttpModule();
        HttpModule viaConnect = shared.connect(server.url());
        Assert.assertNotSame("connect returns a fresh per-request module", shared, viaConnect);
        Assert.assertNotSame("a second connect() gets a module of its own",
                viaConnect, shared.connect(server.url()));

        viaConnect.expectString().get();
        new HttpModule(server.url()).expectString().get();
        Assert.assertTrue(server.requests().get(0).target.startsWith("/svc"));
        Assert.assertEquals("constructor and connect() reach the same address",
                server.requests().get(0).target, server.requests().get(1).target);
    }

    @Test
    public void mapHelpersPopulateParamsDataAndHeaders() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("k1", "v1");
        values.put("k2", null);
        ResponseEntity<?> entity = new HttpModule(server.url())
                .param(values)
                .header(values) // null value must be filtered out
                .contentType(MediaType.TEXT_PLAIN)
                .expectString()
                .get();
        Assert.assertEquals(200, entity.getStatusCodeValue());
        Captured captured = server.requests().get(0);
        Assert.assertTrue(captured.target.endsWith("/svc?k1=v1&k2="));
        Assert.assertEquals("headers with a value must be sent", "v1", captured.headers.get("k1"));
        Assert.assertFalse("header with null value must not be sent", captured.headers.containsKey("k2"));
        Assert.assertEquals("text/plain", captured.headers.get("content-type"));
    }

    @Test
    public void paramWithNullVarargsIsNoOp() {
        HttpModule module = new HttpModule(server.url());
        module.param("ignored", (Object[]) null);
        module.expectString().get();
        Assert.assertTrue("no query string expected: " + server.requests().get(0).target,
                server.requests().get(0).target.endsWith("/svc"));
    }

    @Test
    public void postJsonBodySetsJsonContentType() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", "datapoly");
        ResponseEntity<?> entity = new HttpModule(server.url())
                .body(payload)
                .expectString()
                .post();
        Assert.assertEquals(200, entity.getStatusCodeValue());
        Captured captured = server.requests().get(0);
        Assert.assertEquals("POST", captured.method);
        Assert.assertTrue("content type must be JSON: " + captured.headers,
                captured.headers.get("content-type").startsWith("application/json"));
        Assert.assertTrue("serialized body must carry the field: " + captured.body,
                captured.body.contains("\"name\":\"datapoly\""));
    }

    @Test
    public void putAndDeleteUseTheirMethods() {
        new HttpModule(server.url()).expectString().put();
        new HttpModule(server.url()).expectString().delete();
        Assert.assertEquals("PUT", server.requests().get(0).method);
        Assert.assertEquals("DELETE", server.requests().get(1).method);
    }

    @Test
    public void formDataIsPostedUrlEncoded() {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("field", "value");
        new HttpModule(server.url())
                .data(form)
                .expectString()
                .post();
        Captured captured = server.requests().get(0);
        Assert.assertEquals("field=value", captured.body);
        Assert.assertTrue(captured.headers.get("content-type").startsWith("application/x-www-form-urlencoded"));
    }

    @Test
    public void dataVarargsAppendMultipleValues() {
        new HttpModule(server.url())
                .data("tags", "a", "b")
                .expectString()
                .post();
        Captured captured = server.requests().get(0);
        Assert.assertEquals("tags=a&tags=b", captured.body);
    }

    @Test
    public void expectBytesReturnsRawPayload() {
        server.contentType = "application/octet-stream";
        server.body = new byte[]{1, 2, 3, (byte) 0xFF};
        ResponseEntity<?> entity = new HttpModule(server.url()).expectBytes().get();
        Assert.assertArrayEquals(server.body, (byte[]) entity.getBody());
    }

    @Test
    public void existingQuestionMarkGetsAmpersandAppended() {
        new HttpModule(server.url() + "?z=9")
                .param("a", 1)
                .expectString()
                .get();
        Assert.assertTrue(server.requests().get(0).target.endsWith("/svc?z=9&a=1"));
    }

    @Test
    public void repeatedExecuteDoesNotStackQueryString() {
        HttpModule module = new HttpModule(server.url()).param("a", 1);
        module.expectString().execute();
        module.expectString().execute();
        Assert.assertEquals("/svc?a=1", server.requests().get(0).target);
        Assert.assertEquals("/svc?a=1", server.requests().get(1).target);
    }

    @Test
    public void errorStatusPropagatesAsException() {
        server.status = "500 Internal Server Error";
        try {
            new HttpModule(server.url()).expectString().get();
            Assert.fail("5xx must surface as HttpServerErrorException");
        } catch (HttpServerErrorException expected) {
            Assert.assertEquals(500, expected.getStatusCode().value());
        }
    }

    @Test
    public void methodAndContentTypeStringBuilders() {
        new HttpModule(server.url())
                .method(HttpMethod.POST)
                .contentType("application/xml")
                .expectString()
                .execute();
        Captured captured = server.requests().get(0);
        Assert.assertEquals("POST", captured.method);
        Assert.assertTrue(captured.headers.get("content-type").startsWith("application/xml"));
    }

    // ----------------------------------------------------------- query encoding

    /** Query string of a captured target, decoded the way a servlet container reads it. */
    private static Map<String, List<String>> decodedQuery(String target) {
        Map<String, List<String>> decoded = new LinkedHashMap<>();
        String query = target.substring(target.indexOf('?') + 1);
        for (String pair : query.split("&")) {
            int equals = pair.indexOf('=');
            String name = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            decoded.computeIfAbsent(URLDecoder.decode(name, StandardCharsets.UTF_8),
                    key -> new ArrayList<>()).add(URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return decoded;
    }

    /**
     * Regression: values were pasted into the url as "key=value". An {@code &} or {@code =}
     * injected further parameters, braces tripped the URI template expansion, and a space, a
     * {@code +}, a {@code %} or non-ASCII text arrived as something else.
     */
    @Test
    public void queryValuesAreEncodedAndArriveAsOneDecodedValueEach() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("amp", "a&injected=1");
        values.put("eq", "x=y");
        values.put("space", "two words");
        values.put("plus", "1+1");
        values.put("percent", "100%");
        values.put("braces", "{id}");
        values.put("cjk", "中文 参数");
        values.put("name&injected", "v"); // a key holding a separator is encoded too
        HttpModule module = new HttpModule(server.url());
        values.forEach((name, value) -> Assert.assertSame(module, module.param(name, value)));

        ResponseEntity<?> entity = module.expectString().get();

        Assert.assertEquals(200, entity.getStatusCodeValue());
        Map<String, List<String>> received = decodedQuery(server.requests().get(0).target);
        Assert.assertEquals("neither an injected nor a lost parameter", values.size(), received.size());
        values.forEach((name, value) ->
                Assert.assertEquals("value of " + name, Collections.singletonList(value), received.get(name)));
        // on the wire everything that could break the query string is percent-encoded
        String rawQuery = server.requests().get(0).target.substring(server.requests().get(0).target.indexOf('?') + 1);
        Assert.assertEquals("one separator per parameter: " + rawQuery, values.size() - 1,
                rawQuery.length() - rawQuery.replace("&", "").length());
        Assert.assertFalse("braces never reach the wire unencoded", rawQuery.contains("{"));
    }

    @Test
    public void repeatedAndNumericValuesKeepTheirOrder() {
        new HttpModule(server.url())
                .param("ids", 1L, 2)
                .param("empty", "")
                .expectString()
                .get();
        Assert.assertEquals("/svc?ids=1&ids=2&empty=", server.requests().get(0).target);
    }

    @Test
    public void urlTemplateVariablesAreStillExpanded() throws Exception {
        // the url's own placeholders keep the template expansion they always had; the module
        // never fills the variables map itself, so it is set here directly
        java.lang.reflect.Field variables = HttpModule.class.getDeclaredField("variables");
        variables.setAccessible(true);
        HttpModule module = new HttpModule(server.url() + "/orders/{id}");
        Map<String, Object> vars = new HashMap<>();
        vars.put("id", "42");
        variables.set(module, vars);

        module.param("q", "a b").expectString().get();

        Assert.assertEquals("/svc/orders/42?q=a%20b", server.requests().get(0).target);
    }

    @Test
    public void appendingTheQueryKeepsAnAuthorityThatUriGetHostDoesNotReport() {
        // URI.getHost() is null for a name such as a container service with an underscore.
        // UriComponentsBuilder.fromUri(URI) rebuilds the URI from that null and yields "http:/svc",
        // so a url that always worked would lose its host; the parameters are appended to the URI
        // text instead, and the HTTP client still resolves the authority from it.
        URI underscored = URI.create("http://my_service:8080/svc");
        Assert.assertNull("precondition of this regression", underscored.getHost());
        URI appended = HttpModule.appendQuery(underscored, "q=a%20b");
        Assert.assertEquals("http://my_service:8080/svc?q=a%20b", appended.toASCIIString());
        Assert.assertEquals("my_service:8080", String.valueOf(
                new org.apache.hc.client5.http.classic.methods.HttpUriRequestBase("GET", appended).getAuthority()));

        // an existing query gets '&', and a fragment stays the last part of the url
        Assert.assertEquals("http://user:pw@my_service:8080/svc?z=9&q=a%20b#frag",
                HttpModule.appendQuery(URI.create("http://user:pw@my_service:8080/svc?z=9#frag"), "q=a%20b")
                        .toASCIIString());
        Assert.assertEquals("http://127.0.0.1:9/svc?q=a%20b",
                HttpModule.appendQuery(URI.create("http://127.0.0.1:9/svc"), "q=a%20b").toASCIIString());
    }

    // ----------------------------------------------------------- timeouts and authentication (C4)

    /** The Authorization header HTTP Basic authentication sends for the pair, in the given charset. */
    private static String basic(String username, String password, Charset charset) {
        return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(charset));
    }

    /** The texts of the whole cause chain: which timeout tripped is in there, whatever the client's exception class. */
    private static String causesOf(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable cause = failure; null != cause; cause = cause.getCause()) {
            text.append(cause.getClass().getName()).append(':').append(cause.getMessage()).append(' ');
        }
        return text.toString();
    }

    @Test
    public void timeoutAppliesTheReadTimeoutToThisRequestOnly() {
        // the server answers after 400 ms: a read timeout of 150 ms trips, the default client (60 s) waits it out
        server.responseDelayMs = 400;
        HttpModule module = new HttpModule(server.url()).timeout(100, 150).expectString();
        long started = System.nanoTime();
        try {
            module.get();
            Assert.fail("an answer slower than the read timeout must fail the request");
        } catch (ResourceAccessException expected) {
            Assert.assertTrue("the read timeout must be what ended the call: " + causesOf(expected),
                    causesOf(expected).toLowerCase(Locale.ROOT).contains("timed out")
                            || causesOf(expected).toLowerCase(Locale.ROOT).contains("timeout"));
        }
        Assert.assertTrue("and it ended after the read timeout, not the default 60 s",
                (System.nanoTime() - started) < TimeUnit.SECONDS.toNanos(5));

        // the default client is untouched: the same slow answer is waited for
        Assert.assertEquals("ok", new HttpModule(server.url()).expectString().get().getBody());
        // and the module that timed out did not leak its timeouts into the module connect() hands out
        Assert.assertEquals("ok", module.connect(server.url()).expectString().get().getBody());
        // while its own request keeps the timeouts it named
        server.responseDelayMs = 400;
        try {
            module.get();
            Assert.fail("the named timeouts stay with the request that named them");
        } catch (ResourceAccessException expected) {
            // the same read timeout on the same module
        }
    }

    @Test
    public void aTimeoutThatIsNotReachedLetsTheAnswerThrough() {
        server.responseDelayMs = 150;
        ResponseEntity<?> entity = new HttpModule(server.url()).timeout(100, 5000).expectString().get();
        Assert.assertEquals("ok", entity.getBody());
    }

    @Test
    public void theSameTimeoutPairSharesOneClientAndAnotherPairGetsAnother() throws Exception {
        HttpModule first = new HttpModule(server.url()).timeout(100, 5000);
        HttpModule second = new HttpModule(server.url()).timeout(100, 5000);
        HttpModule other = new HttpModule(server.url()).timeout(300, 5000);
        java.lang.reflect.Field templates = HttpModule.class.getDeclaredField("TIMED_TEMPLATES");
        templates.setAccessible(true);
        com.google.common.cache.Cache<String, RestTemplate> cache =
                (com.google.common.cache.Cache<String, RestTemplate>) templates.get(null);
        Assert.assertSame("one client per timeout pair", first.template(), second.template());
        Assert.assertNotSame("another pair, another client", first.template(), other.template());
        Assert.assertSame(first.template(), cache.getIfPresent("100/5000"));
        Assert.assertEquals("the default client is none of them", HttpModule.template, new HttpModule().template());
    }

    @Test
    public void negativeTimeoutsAreArgumentErrors() {
        try {
            new HttpModule(server.url()).timeout(-1, 100);
            Assert.fail("a negative connect timeout must be refused");
        } catch (com.cs.common.exception.CommonException e) {
            Assert.assertEquals(com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        try {
            new HttpModule(server.url()).timeout(100, -1);
            Assert.fail("a negative read timeout must be refused");
        } catch (com.cs.common.exception.CommonException e) {
            Assert.assertEquals(com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void basicAuthSendsTheAuthorizationHeaderAndReplacesAnEarlierOne() {
        // the pair of RFC 7617's example, and the header the RFC prints for it
        new HttpModule(server.url()).basicAuth("aladdin", "opensesame").expectString().get();
        Assert.assertEquals("Basic YWxhZGRpbjpvcGVuc2VzYW1l", server.requests().get(0).headers.get("authorization"));
        Assert.assertEquals(basic("aladdin", "opensesame", StandardCharsets.UTF_8), "Basic YWxhZGRpbjpvcGVuc2VzYW1l");
        // a password with a colon and a non-ASCII character: the pair is encoded as ISO-8859-1, Spring's default
        // (RFC 7617's legacy charset; an ASCII pair is the same in any charset)
        new HttpModule(server.url()).basicAuth("a", "b:p\u00e4ss").expectString().get();
        Assert.assertEquals(basic("a", "b:p\u00e4ss", StandardCharsets.ISO_8859_1),
                server.requests().get(1).headers.get("authorization"));
        Assert.assertEquals("Basic YTpiOnDkc3M=", basic("a", "b:p\u00e4ss", StandardCharsets.ISO_8859_1));
        // a user name with a colon cannot be sent as Basic authentication: refused as an argument error, not sent
        try {
            new HttpModule(server.url()).basicAuth("a:b", "pw");
            Assert.fail("a user name with a colon must be refused");
        } catch (com.cs.common.exception.CommonException e) {
            Assert.assertEquals(com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        // an Authorization header set before is replaced, not doubled
        new HttpModule(server.url()).header("Authorization", "Bearer t").basicAuth("aladdin", "opensesame").expectString().get();
        Assert.assertEquals(basic("aladdin", "opensesame", StandardCharsets.ISO_8859_1),
                server.requests().get(2).headers.get("authorization"));
    }

    @Test
    public void basicAuthWithoutACredentialIsAnArgumentError() {
        try {
            new HttpModule(server.url()).basicAuth("user", null);
            Assert.fail("a missing password must be refused");
        } catch (com.cs.common.exception.CommonException e) {
            Assert.assertEquals(com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void parameterValuesAreNeverExpandedAsUriTemplates() {
        // a value that looks like a placeholder must travel literally
        new HttpModule(server.url()).param("expr", "{id}").expectString().get();
        Assert.assertEquals("/svc?expr=%7Bid%7D", server.requests().get(0).target);
    }
}
