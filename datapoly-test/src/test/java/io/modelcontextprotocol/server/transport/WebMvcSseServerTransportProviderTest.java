// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package io.modelcontextprotocol.server.transport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.function.EntityResponse;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.servlet.function.ServerResponse.SseBuilder;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.junit.Assert.*;

/**
 * Drives the deprecated HTTP+SSE transport (the {@code /mcp/sse} and {@code /mcp/admin/sse} endpoints)
 * through its package-private handlers with hand-rolled fakes: a Proxy {@link ServerRequest}, a
 * recording {@link SseBuilder} in place of the Servlet-backed stream, and a real {@link McpSyncServer}
 * on top of the provider so a whole handshake runs.
 *
 * <p>What is pinned here are the rules the Streamable HTTP endpoint already lived by (MCP security
 * review): an unauthenticated connect answers 401 in the same shape, and every message of a session
 * re-validates the token that opened it — a token deleted or stripped of its manage flag after the
 * handshake gets 401 and loses the session — while the token itself never reaches the log.
 */
public class WebMvcSseServerTransportProviderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String DATA_TOKEN = "tok-data-7f3a9c";

    private static final String SECOND_TOKEN = "tok-second-91c4e6";

    private static final String MANAGE_TOKEN = "tok-manage-e5b0d2";

    private static final String STREAM_ENDPOINT = "/mcp";

    private static final String DATA_MESSAGE_ENDPOINT = "/mcp/message";

    private static final String DATA_SSE_ENDPOINT = "/mcp/sse";

    private static final String ADMIN_MESSAGE_ENDPOINT = "/mcp/admin/message";

    private static final String ADMIN_SSE_ENDPOINT = "/mcp/admin/sse";

    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"c\",\"version\":\"1\"}}}";

    private static final String INITIALIZED = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";

    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";

    private static final String TOOLS_CALL = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"query\",\"arguments\":{}}}";

    // ---------- connecting: 401 instead of 400, in the Streamable endpoint's shape ----------

    @Test
    public void connectWithNoWrongOrRevokedTokenIs401AndOpensNoSession() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        Harness data = new Harness(tokens, false);

        ServerResponse missing = data.connectResponse(null);
        assertEquals(401, missing.statusCode().value());
        assertEquals("MCP token missing", errorText(missing));

        ServerResponse wrong = data.connectResponse("tok-unknown-000000");
        assertEquals(401, wrong.statusCode().value());
        assertEquals("MCP token invalid", errorText(wrong));

        tokens.revoke(DATA_TOKEN);
        ServerResponse revoked = data.connectResponse(DATA_TOKEN);
        assertEquals(401, revoked.statusCode().value());
        assertEquals("MCP token invalid", errorText(revoked));

        assertTrue("a refused connect opens no session", data.provider.streams.isEmpty());
    }

    /** The admin endpoint: a token that is merely a valid data token is not enough, the manage flag is. */
    @Test
    public void adminConnectRefusesADataOnlyTokenAndAcceptsAManageToken() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        tokens.issue(MANAGE_TOKEN, true);
        Harness admin = new Harness(tokens, true);

        assertEquals(401, admin.connectResponse(null).statusCode().value());
        ServerResponse dataOnly = admin.connectResponse(DATA_TOKEN);
        assertEquals(401, dataOnly.statusCode().value());
        assertEquals("MCP token invalid", errorText(dataOnly));

        RecordingStream stream = admin.connect(MANAGE_TOKEN);
        assertEquals(Collections.singletonList("endpoint:" + ADMIN_MESSAGE_ENDPOINT + "?sessionId=" + stream.sessionId()),
                stream.events);
    }

    /** One server, two transports, one rule: the SSE connect answers exactly what the Streamable POST does. */
    @Test
    public void theRefusalsAreTheOnesTheStreamableEndpointAnswers() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        Harness data = new Harness(tokens, false);
        WebMvcStreamHttpServerProvider streamable = new WebMvcStreamHttpServerProvider(MAPPER,
                tokens.dataChecker(), STREAM_ENDPOINT, data.server);

        ServerResponse sseMissing = data.provider.handleSseConnection(request(Collections.emptyMap(), null));
        ServerResponse streamableMissing = streamable.handlePost(streamableRequest(Collections.emptyMap(), TOOLS_LIST));
        assertEquals(streamableMissing.statusCode(), sseMissing.statusCode());
        assertEquals(errorText(streamableMissing), errorText(sseMissing));

        ServerResponse sseWrong = data.provider.handleSseConnection(
                request(Collections.singletonMap("token", "tok-unknown-000000"), null));
        ServerResponse streamableWrong = streamable.handlePost(
                streamableRequest(Collections.singletonMap("token", "tok-unknown-000000"), TOOLS_LIST));
        assertEquals(streamableWrong.statusCode(), sseWrong.statusCode());
        assertEquals(errorText(streamableWrong), errorText(sseWrong));
    }

    /** Without a checker the transport is as open as it always was: nothing to authenticate, nothing to re-validate. */
    @Test
    public void aProviderWithoutACheckerConnectsWithoutATokenAndStaysOpen() {
        RecordingProvider provider = new RecordingProvider(MAPPER, null, DATA_MESSAGE_ENDPOINT, DATA_SSE_ENDPOINT);
        McpServer.sync(provider).serverInfo("open-server", "1.0.0").build();

        ServerResponse response = provider.handleSseConnection(request(Collections.emptyMap(), null));

        assertEquals(200, response.statusCode().value());
        RecordingStream stream = provider.streams.get(0);
        assertEquals(200, provider.handleMessage(messageRequest(stream, INITIALIZE)).statusCode().value());
        assertEquals(1, stream.messages().size());
        assertFalse(stream.completed);
    }

    // ---------- an open session: the token is re-validated on every message ----------

    @Test
    public void aSessionWhoseTokenIsDeletedIsRefusedWith401AndClosed() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        Harness data = new Harness(tokens, false);
        RecordingStream stream = data.connect(DATA_TOKEN);
        data.handshake(stream);
        int delivered = stream.events.size();
        assertEquals("the handshake answer reached the stream", 1, stream.messages().size());

        tokens.revoke(DATA_TOKEN);

        ServerResponse refused = data.message(stream, TOOLS_CALL);

        assertEquals(401, refused.statusCode().value());
        assertEquals("MCP token invalid", errorText(refused));
        assertEquals("the refused call never runs the tool", 0, data.toolCalls.get());
        assertTrue("the session is closed", stream.completed);
        assertEquals("nothing is delivered on the closed stream", delivered, stream.events.size());

        // the session is gone: a later message is that of an unknown session, and a broadcast skips the stream
        assertEquals(404, data.message(stream, TOOLS_LIST).statusCode().value());
        data.server.notifyToolsListChanged();
        assertEquals(delivered, stream.events.size());
    }

    /** For the admin endpoint "still valid" includes the manage flag, exactly as at connect time. */
    @Test
    public void anAdminSessionIsRefusedOnceItsTokenLosesTheManageFlag() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(MANAGE_TOKEN, true);
        Harness admin = new Harness(tokens, true);
        RecordingStream stream = admin.connect(MANAGE_TOKEN);
        admin.handshake(stream);

        // the token still exists and still opens the data server: only the manage flag is gone
        tokens.withManage.remove(MANAGE_TOKEN);
        assertTrue(tokens.dataChecker().checkTokenValid(MANAGE_TOKEN));

        ServerResponse refused = admin.message(stream, TOOLS_CALL);

        assertEquals(401, refused.statusCode().value());
        assertEquals("MCP token invalid", errorText(refused));
        assertTrue(stream.completed);
        assertEquals("the refused call never runs the tool", 0, admin.toolCalls.get());
        assertEquals(404, admin.message(stream, TOOLS_LIST).statusCode().value());
    }

    @Test
    public void aStillValidSessionIsUnaffectedByAnotherOneBeingRevoked() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        tokens.issue(SECOND_TOKEN, false);
        Harness data = new Harness(tokens, false);
        RecordingStream doomed = data.connect(DATA_TOKEN);
        RecordingStream kept = data.connect(SECOND_TOKEN);
        data.handshake(doomed);
        data.handshake(kept);

        int deliveredToDoomed = doomed.events.size();
        tokens.revoke(DATA_TOKEN);
        assertEquals(401, data.message(doomed, TOOLS_CALL).statusCode().value());
        assertEquals("only the refusal, nothing delivered to the revoked session",
                deliveredToDoomed, doomed.events.size());

        ServerResponse answer = data.message(kept, TOOLS_CALL);

        assertEquals(200, answer.statusCode().value());
        assertEquals("the tool ran for the session that is still valid", 1, data.toolCalls.get());
        assertFalse(kept.completed);
        assertEquals("its answer was delivered", 2, kept.messages().size());

        // ... and a notification still reaches only the living session
        int deliveredToKept = kept.events.size();
        data.server.notifyToolsListChanged();
        assertEquals(deliveredToKept + 1, kept.events.size());
        assertTrue("the closed stream stays silent", doomed.completed);
        assertEquals("the list-change notification skipped the revoked session",
                deliveredToDoomed, doomed.events.size());
    }

    @Test
    public void theTokenIsLookedUpAgainOnEveryMessageOfTheSession() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        Harness data = new Harness(tokens, false);

        RecordingStream stream = data.connect(DATA_TOKEN);
        assertEquals("the connect validates the token once", 1, tokens.lookups);

        data.handshake(stream);
        data.message(stream, TOOLS_CALL);
        data.message(stream, TOOLS_LIST);

        // connect + initialize + initialized + tools/call + tools/list
        assertEquals(5, tokens.lookups);
        assertFalse(stream.completed);
    }

    @Test
    public void aStreamThatEndsDropsItsSession() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        Harness data = new Harness(tokens, false);
        RecordingStream stream = data.connect(DATA_TOKEN);
        data.handshake(stream);

        stream.disconnect();

        assertEquals(404, data.message(stream, TOOLS_LIST).statusCode().value());
    }

    /** The answers that have nothing to do with authentication are the ones they always were. */
    @Test
    public void malformedAndUnknownMessagesKeepTheirAnswers() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        Harness data = new Harness(tokens, false);

        ServerResponse noSessionId = data.provider.handleMessage(request(Collections.emptyMap(), TOOLS_LIST));
        assertEquals(400, noSessionId.statusCode().value());

        ServerResponse unknown = data.provider.handleMessage(
                request(Collections.singletonMap("sessionId", "no-such-session"), TOOLS_LIST));
        assertEquals(404, unknown.statusCode().value());
        assertEquals("Session not found: no-such-session", errorText(unknown));

        RecordingStream stream = data.connect(DATA_TOKEN);
        data.handshake(stream);
        ServerResponse malformed = data.message(stream, "{not json");
        assertEquals(400, malformed.statusCode().value());
        assertEquals("Invalid message format", errorText(malformed));
        assertFalse("a malformed message costs no session", stream.completed);
    }

    /**
     * Every refusal is a JSON-RPC error object with a fixed sentence. The transports used to answer with a
     * bare McpError, which the MVC converter serialized as a Throwable bean — stack frames, class names and
     * the exception's own text included — to any caller, token or not.
     */
    @Test
    public void errorBodiesAreJsonRpcErrorsThatCarryNoThrowableDetail() throws Exception {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        Harness data = new Harness(tokens, false);

        ServerResponse missing = data.connectResponse(null);
        assertEquals(401, missing.statusCode().value());
        McpSchema.JSONRPCResponse.JSONRPCError error = WebMvcJsonRpcErrors.errorOf(missing);
        assertEquals("MCP token missing", error.getMessage());
        String rendered = new ObjectMapper().writeValueAsString(((EntityResponse<?>) missing).entity());
        assertEquals("{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32600,\"message\":\"MCP token missing\"}}", rendered);
        assertFalse("no stack frame reaches the caller", rendered.contains("stackTrace"));

        ServerResponse unknown = data.provider.handleMessage(
                request(Collections.singletonMap("sessionId", "no-such-session"), TOOLS_LIST));
        assertEquals(-32600, WebMvcJsonRpcErrors.errorOf(unknown).getCode());
    }

    /**
     * A request that arrives before notifications/initialized used to wait on an exchange that never
     * comes: the request never completed, and the POST behind it held the worker thread until the
     * transport's wait ran out. It now gets the spec's answer at once, on the stream, and the session
     * stays usable.
     */
    @Test
    public void aRequestBeforeInitializationIsRefusedAtOnceWithServerNotInitialized() {
        FakeTokens tokens = new FakeTokens();
        tokens.issue(DATA_TOKEN, false);
        Harness data = new Harness(tokens, false);
        RecordingStream stream = data.connect(DATA_TOKEN);
        assertEquals(200, data.message(stream, INITIALIZE).statusCode().value());

        long started = System.nanoTime();
        ServerResponse refused = data.message(stream, TOOLS_LIST);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

        assertEquals(200, refused.statusCode().value());
        assertTrue("the refusal is immediate, not after the transport's wait: " + elapsedMillis + " ms",
                elapsedMillis < 5_000L);
        assertTrue("the refusal names the spec's code: " + stream.events,
                stream.events.get(stream.events.size() - 1).contains("\"code\":-32002"));
        assertEquals("nothing reached the tool", 0, data.toolCalls.get());
        assertFalse("the session stays open", stream.completed);

        // once initialized the same request is served
        assertEquals(200, data.message(stream, INITIALIZED).statusCode().value());
        assertEquals(200, data.message(stream, TOOLS_LIST).statusCode().value());
        assertTrue(String.valueOf(stream.events.get(stream.events.size() - 1)),
                stream.events.get(stream.events.size() - 1).contains("query"));
    }

    @Test
    public void theTokenNeverReachesTheLog() {
        Logger logger = (Logger) LoggerFactory.getLogger(WebMvcSseServerTransportProvider.class);
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try {
            FakeTokens tokens = new FakeTokens();
            tokens.issue(DATA_TOKEN, false);
            tokens.issue(MANAGE_TOKEN, true);
            Harness data = new Harness(tokens, false);
            data.connectResponse(null);
            data.connectResponse("tok-unknown-000000");
            RecordingStream stream = data.connect(DATA_TOKEN);
            data.handshake(stream);
            data.message(stream, TOOLS_CALL);
            tokens.revoke(DATA_TOKEN);
            data.message(stream, TOOLS_LIST);
            data.message(stream, TOOLS_LIST);
            data.provider.handleSseConnection(
                    request(Collections.singletonMap("token", MANAGE_TOKEN), null));

            assertFalse("the flow logs something at DEBUG, so the check below is not vacuous", appender.list.isEmpty());
            for (ILoggingEvent event : appender.list) {
                String line = event.getFormattedMessage();
                assertFalse(line, line.contains(DATA_TOKEN));
                assertFalse(line, line.contains(MANAGE_TOKEN));
                Object[] arguments = event.getArgumentArray();
                if (null != arguments) {
                    for (Object argument : arguments) {
                        String value = String.valueOf(argument);
                        assertFalse(value, value.contains(DATA_TOKEN) || value.contains(MANAGE_TOKEN));
                    }
                }
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(previousLevel);
        }
    }

    // ---------- fixtures ----------

    /**
     * The token store as the two manager checkers see it: a token is data-valid while it exists, and
     * admin-valid while it also carries the manage flag. Every validation is counted.
     */
    private static final class FakeTokens {

        private final Set<String> existing = new HashSet<>();

        private final Set<String> withManage = new HashSet<>();

        private int lookups;

        void issue(String token, boolean manage) {
            existing.add(token);
            if (manage) {
                withManage.add(token);
            }
        }

        void revoke(String token) {
            existing.remove(token);
            withManage.remove(token);
        }

        /** What the data server is constructed with: any existing token. */
        WebMvcSseServerAuthChecker dataChecker() {
            return new Checker(existing::contains, this);
        }

        /** What the admin server is constructed with: only a token that still carries the manage flag. */
        WebMvcSseServerAuthChecker adminChecker() {
            return new Checker(token -> existing.contains(token) && withManage.contains(token), this);
        }
    }

    private record Checker(Predicate<String> valid, FakeTokens store) implements WebMvcSseServerAuthChecker {

        @Override
        public String getTokenParamName() {
            return "token";
        }

        @Override
        public boolean checkTokenValid(String token) {
            store.lookups++;
            return valid.test(token);
        }
    }

    /** The provider with the connect callback run against a recording stream instead of the Servlet-backed one. */
    private static final class RecordingProvider extends WebMvcSseServerTransportProvider {

        private final List<RecordingStream> streams = new ArrayList<>();

        RecordingProvider(ObjectMapper objectMapper, WebMvcSseServerAuthChecker checker,
                          String messageEndpoint, String sseEndpoint) {
            super(objectMapper, checker, messageEndpoint, sseEndpoint);
        }

        @Override
        ServerResponse sseResponse(Consumer<SseBuilder> consumer) {
            ServerResponse response = super.sseResponse(consumer);
            RecordingStream stream = new RecordingStream();
            streams.add(stream);
            // what MVC does when it renders the SSE response
            consumer.accept(stream);
            return response;
        }
    }

    /**
     * The server's end of one SSE stream. Events are recorded as {@code event:data}; once completed,
     * later writes are dropped the way Spring's builder drops them, and counted.
     */
    private static final class RecordingStream implements SseBuilder {

        private final List<String> events = new ArrayList<>();

        private final List<Runnable> completionCallbacks = new ArrayList<>();

        private final List<Runnable> timeoutCallbacks = new ArrayList<>();

        private final List<Consumer<Throwable>> errorCallbacks = new ArrayList<>();

        private boolean completed;

        private int lateWrites;

        private String event;

        @Override
        public SseBuilder id(String id) {
            return this;
        }

        @Override
        public SseBuilder event(String eventName) {
            this.event = eventName;
            return this;
        }

        @Override
        public SseBuilder retry(Duration retry) {
            return this;
        }

        @Override
        public SseBuilder comment(String comment) {
            return this;
        }

        @Override
        public void data(Object object) {
            if (completed) {
                lateWrites++;
                return;
            }
            events.add(event + ":" + object);
        }

        @Override
        public void send(Object object) {
            data(object);
        }

        @Override
        public void send() {
            events.add("");
        }

        @Override
        public void error(Throwable throwable) {
            complete();
        }

        @Override
        public void complete() {
            if (completed) {
                return;
            }
            completed = true;
            // the container runs the completion callbacks of a finished stream
            completionCallbacks.forEach(Runnable::run);
        }

        @Override
        public SseBuilder onTimeout(Runnable onTimeout) {
            timeoutCallbacks.add(onTimeout);
            return this;
        }

        @Override
        public SseBuilder onError(Consumer<Throwable> onError) {
            errorCallbacks.add(onError);
            return this;
        }

        @Override
        public SseBuilder onComplete(Runnable onCompletion) {
            completionCallbacks.add(onCompletion);
            return this;
        }

        /** The session id the endpoint event handed to the client. */
        String sessionId() {
            String endpointEvent = events.get(0);
            assertTrue(endpointEvent, endpointEvent.startsWith("endpoint:"));
            return endpointEvent.substring(endpointEvent.indexOf("sessionId=") + "sessionId=".length());
        }

        /** The JSON-RPC messages the server pushed, in order. */
        List<String> messages() {
            List<String> messages = new ArrayList<>();
            for (String event : events) {
                if (event.startsWith("message:")) {
                    messages.add(event.substring("message:".length()));
                }
            }
            return messages;
        }

        /** The client goes away: what the container reports through the completion callback. */
        void disconnect() {
            assertFalse(completed);
            completionCallbacks.forEach(Runnable::run);
        }
    }

    /** One wired server: the provider under test with a real McpSyncServer on top and one counting tool. */
    private static final class Harness {

        private final FakeTokens tokens;

        private final RecordingProvider provider;

        private final McpSyncServer server;

        private final AtomicInteger toolCalls = new AtomicInteger();

        Harness(FakeTokens tokens, boolean adminEndpoints) {
            this.tokens = tokens;
            this.provider = new RecordingProvider(MAPPER,
                    adminEndpoints ? tokens.adminChecker() : tokens.dataChecker(),
                    adminEndpoints ? ADMIN_MESSAGE_ENDPOINT : DATA_MESSAGE_ENDPOINT,
                    adminEndpoints ? ADMIN_SSE_ENDPOINT : DATA_SSE_ENDPOINT);
            this.server = McpServer.sync(provider)
                    .serverInfo(adminEndpoints ? "test-admin-server" : "test-server", "1.0.0")
                    .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                    .build();
            server.addTool(new McpServerFeatures.SyncToolSpecification(
                    new McpSchema.Tool("query", "a data tool", "{\"type\":\"object\"}"),
                    (exchange, arguments) -> {
                        toolCalls.incrementAndGet();
                        return new McpSchema.CallToolResult(
                                Collections.singletonList(new McpSchema.TextContent("rows")), null);
                    }));
        }

        /** The connect answer for a token ({@code null} for no token at all). */
        ServerResponse connectResponse(String token) {
            return provider.handleSseConnection(request(
                    null == token ? Collections.emptyMap() : Collections.singletonMap("token", token), null));
        }

        /** Connects with a valid token and hands back the stream the server writes to. */
        RecordingStream connect(String token) {
            ServerResponse response = connectResponse(token);
            assertEquals("a valid token opens the stream", 200, response.statusCode().value());
            return provider.streams.get(provider.streams.size() - 1);
        }

        void handshake(RecordingStream stream) {
            assertEquals(200, message(stream, INITIALIZE).statusCode().value());
            assertEquals(200, message(stream, INITIALIZED).statusCode().value());
        }

        ServerResponse message(RecordingStream stream, String body) {
            return provider.handleMessage(messageRequest(stream, body));
        }
    }

    /** A POST to the message endpoint of one open session. */
    private static ServerRequest messageRequest(RecordingStream stream, String body) {
        return request(Collections.singletonMap("sessionId", stream.sessionId()), body);
    }

    /** The message of the JSON-RPC error an error answer carries; the body is never a bare {@link McpError}. */
    private static String errorText(ServerResponse response) {
        return WebMvcJsonRpcErrors.errorOf(response).getMessage();
    }

    /** A GET to the SSE endpoint carrying only query parameters. */
    private static ServerRequest request(Map<String, String> params, String body) {
        return (ServerRequest) Proxy.newProxyInstance(WebMvcSseServerTransportProviderTest.class.getClassLoader(),
                new Class<?>[]{ServerRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "param":
                            return Optional.ofNullable(params.get((String) args[0]));
                        case "params":
                            return params;
                        case "headers":
                            return proxyHeaders(new HttpHeaders());
                        case "body":
                            return body;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "fake-request " + params.keySet();
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
    }

    /** A POST to the Streamable endpoint with the Accept header it requires. */
    private static ServerRequest streamableRequest(Map<String, String> params, String body) {
        HttpHeaders httpHeaders = new HttpHeaders();
        httpHeaders.add("Accept", "application/json, text/event-stream");
        return (ServerRequest) Proxy.newProxyInstance(WebMvcSseServerTransportProviderTest.class.getClassLoader(),
                new Class<?>[]{ServerRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "param":
                            return Optional.ofNullable(params.get((String) args[0]));
                        case "headers":
                            return proxyHeaders(httpHeaders);
                        case "body":
                            return body;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
    }

    private static ServerRequest.Headers proxyHeaders(HttpHeaders httpHeaders) {
        return (ServerRequest.Headers) Proxy.newProxyInstance(
                WebMvcSseServerTransportProviderTest.class.getClassLoader(),
                new Class<?>[]{ServerRequest.Headers.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "asHttpHeaders":
                            return httpHeaders;
                        case "accept":
                            return httpHeaders.getAccept();
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0D;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        return 0;
    }
}
