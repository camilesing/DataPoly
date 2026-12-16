// Use of this source code is governed by a BSD-style license
package com.cs.gateway.filter;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cs.common.consts.Constants;
import com.cs.core.gateway.FirewallFilterService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseCookie;
import org.springframework.http.server.RequestPath;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Hooks;

import org.reactivestreams.Publisher;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/**
 * ClientAddressFilter behavior without a Spring container: firewall allow/deny on both the
 * hot (rules loaded) and cold (lazy load offloaded to boundedElastic) paths, fail-closed 503
 * when rules are unavailable, the /token/generate per-IP rate limit, and rule refresh error handling.
 * Hand-written reactive fakes stand in for ServerWebExchange/ServerHttpRequest/ServerHttpResponse;
 * mutate() on them copies, the way the real ones do — which the one test that pins the client-IP
 * header replacement checks against Spring's own mock request as well.
 */
public class ClientAddressFilterTest {

    private ClientAddressFilter filter;
    private FakeFirewallService firewall;
    private RecordingChain chain;

    @Before
    public void setUp() throws Exception {
        filter = new ClientAddressFilter();
        firewall = new FakeFirewallService();
        chain = new RecordingChain();
        inject("firewallFilterService", firewall);
        // rate limit disabled by default so only the tests that care about it turn it on
        inject("tokenRateLimitPerMinute", 0);
        Hooks.onErrorDropped(e -> {
        });
    }

    @After
    public void tearDown() {
        // the dropped-error hook is JVM-global: other test classes must not inherit this silencer
        Hooks.resetOnErrorDropped();
    }

    /* --------------------------- hot path: rules loaded --------------------------- */

    @Test
    public void allowedRequestPassesChainAndStampsGatewayHeader() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;

        FakeExchange exchange = exchange("GET", "/api/demo", "10.1.2.3");
        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        assertEquals(1, chain.calls.size());
        // the header is stamped on a derived exchange: the fakes copy on mutate like the real ones,
        // so an un-mutated exchange handed downstream would still be without it
        assertNotSame("the chain must get a mutated exchange, not the incoming one", exchange, chain.calls.get(0));
        assertNull("the incoming request is never written to",
                exchange.getRequest().getHeaders().getFirst(Constants.REQUEST_HEADER_GATEWAY_IP));
        ServerHttpRequest seen = chain.calls.get(0).getRequest();
        assertNotNull(seen.getHeaders().getFirst(Constants.REQUEST_HEADER_GATEWAY_IP));
        assertNotNull("gateway IP header must be a real address",
                java.net.InetAddress.getByName(seen.getHeaders().getFirst(Constants.REQUEST_HEADER_GATEWAY_IP)));
        assertNull(exchange.getResponse().getStatusCode());
    }

    @Test
    public void blockedClientGets403JsonAndStopsChain() {
        firewall.loaded = true;
        firewall.accessible = false;

        FakeExchange exchange = exchange("POST", "/api/x", "10.9.9.9");
        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        assertEquals("blocked request must not reach the chain", 0, chain.calls.size());
        FakeResponse response = exchange.getResponse();
        assertEquals(403, response.getStatusCode().value());
        assertEquals("application/json;charset=UTF-8", response.getHeaders().getContentType().toString());
        assertTrue("body must carry the 403 code, was: " + response.getBody(),
                response.getBody().contains("\"code\":403"));
        assertTrue("body must mention the denied client address", response.getBody().contains("10.9.9.9"));
    }

    /**
     * Regression: the services behind the gateway keyed their lockouts on the peer address, which is
     * always the gateway's — one bucket for every client of a clientId or username, so a stranger
     * could lock a client or the administrator out by failing a few times. The gateway now states
     * the client address it saw itself, as a single value that replaces whatever the caller sent:
     * a client must not pick its own lockout bucket, nor hide in a victim's.
     */
    @Test
    public void theClientAddressHeaderIsTheGatewaySeenClientAndNothingTheCallerSent() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;

        FakeExchange exchange = exchange("POST", "/token/generate", "203.0.113.7");
        ((FakeRequest) exchange.getRequest()).headers.put(Constants.REQUEST_HEADER_CLIENT_IP,
                new ArrayList<>(Arrays.asList("1.2.3.4", "127.0.0.1")));
        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        ServerHttpRequest seen = chain.calls.get(0).getRequest();
        assertEquals("exactly one value — the client this gateway saw",
                Collections.singletonList("203.0.113.7"),
                seen.getHeaders().get(Constants.REQUEST_HEADER_CLIENT_IP));
        // the incoming request is never written to: it still carries what the caller sent
        assertEquals(Arrays.asList("1.2.3.4", "127.0.0.1"),
                exchange.getRequest().getHeaders().get(Constants.REQUEST_HEADER_CLIENT_IP));
        assertNotNull("the gateway's own address header stays what it was",
                seen.getHeaders().getFirst(Constants.REQUEST_HEADER_GATEWAY_IP));
    }

    /**
     * The proof with Spring's real request builder rather than the hand-written fakes: a header name
     * is case-insensitive on the wire, and a caller may spell it any way it likes. Every spelling it
     * used is gone from the routed request, exactly one value is left, and the incoming request is
     * not written to.
     */
    @Test
    public void noSpellingOfTheClientAddressHeaderSurvivesWithTheRealRequestBuilder() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/token/generate")
                .remoteAddress(new InetSocketAddress("203.0.113.7", 34567))
                .header("x-datapoly-client-ip", "1.2.3.4")
                .header("X-Datapoly-Client-Ip", "5.6.7.8", "127.0.0.1"));

        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        assertEquals(1, chain.calls.size());
        HttpHeaders seen = chain.calls.get(0).getRequest().getHeaders();
        List<String> spellings = seen.keySet().stream()
                .filter(Constants.REQUEST_HEADER_CLIENT_IP::equalsIgnoreCase).toList();
        assertEquals("one spelling of the name", Collections.singletonList(Constants.REQUEST_HEADER_CLIENT_IP), spellings);
        assertEquals("one value: the client this gateway saw, none of the forged ones",
                Collections.singletonList("203.0.113.7"), seen.get(Constants.REQUEST_HEADER_CLIENT_IP));
        assertEquals("the lower-case lookup is the same header", Collections.singletonList("203.0.113.7"),
                seen.get("x-datapoly-client-ip"));
        assertEquals("the incoming request is not written to: the gateway stamps only the copy it forwards",
                "1.2.3.4", exchange.getRequest().getHeaders().getFirst(Constants.REQUEST_HEADER_CLIENT_IP));
    }

    @Test
    public void theClientAddressHeaderIsStampedForEveryForwardedRequest() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;

        // no forged value at all, and not only on the token path
        for (String path : new String[]{"/token/generate", "/datapoly/manager/api/v1/user/login", "/api/demo"}) {
            FakeExchange exchange = exchange("POST", path, "198.51.100.9");
            filter.filter(exchange, chain).block(Duration.ofSeconds(5));
            ServerHttpRequest seen = chain.calls.get(chain.calls.size() - 1).getRequest();
            assertEquals(path, Collections.singletonList("198.51.100.9"),
                    seen.getHeaders().get(Constants.REQUEST_HEADER_CLIENT_IP));
        }
    }

    /**
     * The client address is passed as the JDK prints it — an IPv6 client in its full form, every
     * group written out — always the same spelling for the same client, so it is a stable key.
     * Judging it is the services' job.
     */
    @Test
    public void anIpv6ClientIsPassedThroughAsTheGatewaySeesIt() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        FakeRequest request = new FakeRequest(HttpMethod.POST, URI.create("http://gateway:8080/token/generate"),
                new InetSocketAddress("2001:db8::1", 34567));

        filter.filter(new FakeExchange(request), chain).block(Duration.ofSeconds(5));

        assertEquals(1, chain.calls.size());
        assertEquals(Collections.singletonList("2001:db8:0:0:0:0:0:1"),
                chain.calls.get(0).getRequest().getHeaders().get(Constants.REQUEST_HEADER_CLIENT_IP));
        assertTrue("and that spelling is an IP literal the services' judge accepts",
                com.cs.common.util.InetUtils.isIpLiteral(
                        chain.calls.get(0).getRequest().getHeaders().getFirst(Constants.REQUEST_HEADER_CLIENT_IP)));
    }

    @Test
    public void aRefusedRequestIsNotForwardedSoNoClientAddressIsStamped() throws Exception {
        firewall.loaded = true;
        firewall.accessible = false;

        FakeExchange exchange = exchange("POST", "/token/generate", "203.0.113.7");
        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        assertEquals(0, chain.calls.size());
    }

    @Test
    public void getOrderIsZero() {
        assertEquals(0, filter.getOrder());
    }

    /* ---------------------- /token/generate per-IP rate limit ---------------------- */

    @Test
    public void tokenGenerateRateLimitedAfterConfiguredPerMinute() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        inject("tokenRateLimitPerMinute", 2);

        for (int i = 0; i < 2; i++) {
            FakeExchange exchange = exchange("POST", "/token/generate", "203.0.113.7");
            filter.filter(exchange, chain).block(Duration.ofSeconds(5));
            assertNull("request " + (i + 1) + " within the limit must pass",
                    exchange.getResponse().getStatusCode());
        }
        assertEquals(2, chain.calls.size());

        FakeExchange third = exchange("POST", "/token/generate", "203.0.113.7");
        filter.filter(third, chain).block(Duration.ofSeconds(5));
        assertEquals(429, third.getResponse().getStatusCode().value());
        assertTrue(third.getResponse().getBody().contains("\"code\":429"));
        assertEquals("the limited request must not reach the chain", 2, chain.calls.size());

        // other paths from the same client are unaffected by the token-path window
        FakeExchange otherPath = exchange("GET", "/api/other", "203.0.113.7");
        filter.filter(otherPath, chain).block(Duration.ofSeconds(5));
        assertNull(otherPath.getResponse().getStatusCode());
        assertEquals(3, chain.calls.size());

        // a different client has its own window
        FakeExchange otherClient = exchange("POST", "/token/generate", "198.51.100.9");
        filter.filter(otherClient, chain).block(Duration.ofSeconds(5));
        assertNull(otherClient.getResponse().getStatusCode());
        assertEquals(4, chain.calls.size());
    }

    /**
     * The path the token route really matches: ";" path parameters are dropped within each
     * segment and one trailing slash is removed.
     */
    @Test
    public void tokenPathIgnoresPathParametersAndOneTrailingSlash() {
        assertEquals("/token/generate", ClientAddressFilter.tokenPath("/token/generate"));
        assertEquals("/token/generate", ClientAddressFilter.tokenPath("/token/generate;x=1"));
        assertEquals("/token/generate", ClientAddressFilter.tokenPath("/token/generate/"));
        assertEquals("/token/generate", ClientAddressFilter.tokenPath("/token;x/generate"));
        assertEquals("/token/generate", ClientAddressFilter.tokenPath("/token;a=1/generate;b=2/"));
        // only the parameters and that one slash go: segments and any further slash stay what they are
        // (the token route forwards none of the spellings below, so none of them needs the limit)
        assertEquals("/api/token/generate", ClientAddressFilter.tokenPath("/api/token/generate"));
        assertEquals("/token/generate/", ClientAddressFilter.tokenPath("/token/generate//"));
        assertEquals("/token//generate", ClientAddressFilter.tokenPath("/token//generate"));
        assertEquals("/token/generate/other", ClientAddressFilter.tokenPath("/token/generate/other"));
        assertEquals("/", ClientAddressFilter.tokenPath("/"));
    }

    /**
     * Regression: the token route is a PathPattern, which ignores path parameters and a trailing
     * slash (and MVC strips the parameters again before the controller runs), so these spellings all
     * reached the executor — while the rate limit compared the raw path for equality and let every
     * one of them through.
     */
    @Test
    public void everySpellingThatReachesTheTokenEndpointIsRateLimited() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        inject("tokenRateLimitPerMinute", 2);

        String[] spellings = {"/token/generate", "/token/generate;x=1", "/token/generate/", "/token;x/generate",
                "/token/generate/;x=1"};
        int host = 1;
        int passed = 0;
        for (String spelling : spellings) {
            String client = "203.0.113." + host++;
            for (int i = 0; i < 2; i++) {
                FakeExchange exchange = exchange("POST", spelling, client);
                filter.filter(exchange, chain).block(Duration.ofSeconds(5));
                assertNull(spelling + " within the limit must pass", exchange.getResponse().getStatusCode());
                passed++;
            }
            FakeExchange third = exchange("POST", spelling, client);
            filter.filter(third, chain).block(Duration.ofSeconds(5));
            assertEquals(spelling, 429, third.getResponse().getStatusCode().value());
            assertTrue(third.getResponse().getBody().contains("\"code\":429"));
        }
        assertEquals("only the requests within the limit reach the chain", passed, chain.calls.size());
    }

    /** They are one endpoint: the spellings share a single per-IP window instead of a window each. */
    @Test
    public void tokenPathSpellingsShareOneWindowPerClient() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        inject("tokenRateLimitPerMinute", 2);
        String client = "198.51.100.4";

        for (String spelling : new String[]{"/token/generate", "/token/generate;x=1"}) {
            FakeExchange exchange = exchange("POST", spelling, client);
            filter.filter(exchange, chain).block(Duration.ofSeconds(5));
            assertNull(spelling, exchange.getResponse().getStatusCode());
        }
        for (String spelling : new String[]{"/token/generate/", "/token;x/generate", "/token/generate"}) {
            FakeExchange limited = exchange("POST", spelling, client);
            filter.filter(limited, chain).block(Duration.ofSeconds(5));
            assertEquals(spelling, 429, limited.getResponse().getStatusCode().value());
        }
        assertEquals(2, chain.calls.size());
    }

    /** Normalization is for the token path only: parameters on any other path change nothing. */
    @Test
    public void pathParametersOnOtherPathsAreNotRateLimited() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        inject("tokenRateLimitPerMinute", 1);

        for (String path : new String[]{"/api/token/generate;x=1", "/api/x;a=1", "/token/other/"}) {
            for (int i = 0; i < 3; i++) {
                FakeExchange exchange = exchange("POST", path, "192.0.2.5");
                filter.filter(exchange, chain).block(Duration.ofSeconds(5));
                assertNull(path, exchange.getResponse().getStatusCode());
            }
        }
        assertEquals(9, chain.calls.size());
    }

    @Test
    public void zeroRateLimitDisablesWindow() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        inject("tokenRateLimitPerMinute", 0);

        for (int i = 0; i < 12; i++) {
            FakeExchange exchange = exchange("POST", "/token/generate", "203.0.113.8");
            filter.filter(exchange, chain).block(Duration.ofSeconds(5));
            assertNull(exchange.getResponse().getStatusCode());
        }
        assertEquals(12, chain.calls.size());
    }

    /* ---------------- cold path: rules not loaded, lazy evaluation ---------------- */

    @Test
    public void coldPathOffloadsCheckAndAllows() {
        firewall.loaded = false;
        firewall.accessible = true;

        FakeExchange exchange = exchange("GET", "/api/cold", "10.0.0.1");
        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        assertTrue("lazy evaluation must consult the firewall service", firewall.canAccessCalls.contains("10.0.0.1"));
        assertEquals(1, chain.calls.size());
    }

    @Test
    public void coldPathBlockedWrites403() {
        firewall.loaded = false;
        firewall.accessible = false;

        FakeExchange exchange = exchange("GET", "/api/cold", "10.0.0.2");
        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        assertEquals(403, exchange.getResponse().getStatusCode().value());
        assertEquals(0, chain.calls.size());
    }

    @Test
    public void coldPathRulesUnavailableFailsClosedWith503() {
        firewall.loaded = false;
        firewall.accessible = false;
        firewall.throwOnCanAccess = new IllegalStateException("db down");

        FakeExchange exchange = exchange("GET", "/api/cold", "10.0.0.3");
        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        assertEquals("fail-closed: unavailable rules reject with 503",
                503, exchange.getResponse().getStatusCode().value());
        assertTrue(exchange.getResponse().getBody().contains("\"code\":1"));
        assertEquals(0, chain.calls.size());
        assertEquals("application/json;charset=UTF-8",
                exchange.getResponse().getHeaders().getContentType().toString());
    }

    @Test
    public void staleRateWindowsArePrunedAboveTrackLimit() throws Exception {
        inject("tokenRateLimitPerMinute", 1);
        // fill the tracker past RATE_TRACK_MAX_SIZE with windows that expired 2 minutes ago
        Field windowsField = ClientAddressFilter.class.getDeclaredField("tokenRateWindows");
        windowsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.concurrent.ConcurrentHashMap<String, Object> windows =
                (java.util.concurrent.ConcurrentHashMap<String, Object>) windowsField.get(filter);
        Class<?> windowClass = Class.forName(
                "com.cs.gateway.filter.ClientAddressFilter$TokenRateWindow");
        java.lang.reflect.Constructor<?> ctor = windowClass.getDeclaredConstructor(long.class);
        ctor.setAccessible(true);
        long stale = System.currentTimeMillis() - 120_000L;
        for (int i = 0; i <= 10000; i++) {
            windows.put("stale-" + i, ctor.newInstance(stale));
        }

        java.lang.reflect.Method allowed = ClientAddressFilter.class
                .getDeclaredMethod("isTokenRequestAllowed", String.class);
        allowed.setAccessible(true);
        Boolean result = (Boolean) allowed.invoke(filter, "fresh-ip");
        assertTrue(result);
        assertEquals("only the fresh window must survive the prune", 1, windows.size());
        assertTrue(windows.containsKey("fresh-ip"));
    }

    @Test
    public void staleWindowIsReplacedByAFreshOne() throws Exception {
        inject("tokenRateLimitPerMinute", 2);
        Field windowsField = ClientAddressFilter.class.getDeclaredField("tokenRateWindows");
        windowsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.concurrent.ConcurrentHashMap<String, Object> windows =
                (java.util.concurrent.ConcurrentHashMap<String, Object>) windowsField.get(filter);
        Class<?> windowClass = Class.forName(
                "com.cs.gateway.filter.ClientAddressFilter$TokenRateWindow");
        java.lang.reflect.Constructor<?> ctor = windowClass.getDeclaredConstructor(long.class);
        ctor.setAccessible(true);
        // below the prune threshold, so the stale entry survives until the compute sees it
        windows.put("stale-ip", ctor.newInstance(System.currentTimeMillis() - 120_000L));

        java.lang.reflect.Method allowed = ClientAddressFilter.class
                .getDeclaredMethod("isTokenRequestAllowed", String.class);
        allowed.setAccessible(true);
        assertTrue((Boolean) allowed.invoke(filter, "stale-ip"));
        // the stale window was replaced by a fresh counter starting from 1
        Object window = windows.get("stale-ip");
        java.lang.reflect.Method count = windowClass.getDeclaredMethod("incrementAndGet");
        count.setAccessible(true);
        assertEquals(2, ((Integer) count.invoke(window)).intValue());
    }

    @Test
    public void pruneKeepsFreshWindowsAndDropsStaleOnes() throws Exception {
        inject("tokenRateLimitPerMinute", 1);
        Field windowsField = ClientAddressFilter.class.getDeclaredField("tokenRateWindows");
        windowsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.concurrent.ConcurrentHashMap<String, Object> windows =
                (java.util.concurrent.ConcurrentHashMap<String, Object>) windowsField.get(filter);
        Class<?> windowClass = Class.forName(
                "com.cs.gateway.filter.ClientAddressFilter$TokenRateWindow");
        java.lang.reflect.Constructor<?> ctor = windowClass.getDeclaredConstructor(long.class);
        ctor.setAccessible(true);
        long now = System.currentTimeMillis();
        long stale = now - 120_000L;
        for (int i = 0; i < 10000; i++) {
            windows.put("stale-" + i, ctor.newInstance(stale));
        }
        for (int i = 0; i < 10; i++) {
            windows.put("fresh-" + i, ctor.newInstance(now));
        }

        java.lang.reflect.Method allowed = ClientAddressFilter.class
                .getDeclaredMethod("isTokenRequestAllowed", String.class);
        allowed.setAccessible(true);
        assertTrue((Boolean) allowed.invoke(filter, "prune-test"));
        // the 10 fresh windows survive; every stale one is dropped; plus the new window
        assertEquals(11, windows.size());
    }

    /* ------------------------------ rule refresh cron ------------------------------ */

    @Test
    public void loadFlowRulesRefreshesRules() {
        firewall.loaded = true;
        filter.loadFlowRules();
        assertEquals(1, firewall.refreshCalls);
    }

    @Test
    public void loadFlowRulesSwallowsRefreshFailure() {
        firewall.throwOnRefresh = new IllegalStateException("dao down");
        filter.loadFlowRules();
        assertEquals(1, firewall.refreshCalls);
    }

    /* ---------------------------------- trace id ---------------------------------- */

    private static final Pattern TRACE_ID_TAIL = Pattern.compile("traceId : (\\S+)$");
    private static final String UUID = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    /**
     * The caller may bring its own id — an external system that has one wants the whole call filed
     * under it. The well-formed value is kept, as the single value under the one spelling: the
     * caller's other spellings and further values are gone from the routed request, and the incoming
     * request is never written to.
     */
    @Test
    public void aWellFormedTraceIdFromTheCallerIsKeptAsTheSingleValue() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/demo")
                .remoteAddress(new InetSocketAddress("203.0.113.7", 34567))
                .header("x-datapoly-trace-id", "caller-chosen-id")
                .header("X-Datapoly-Trace-Id", "also-sent", "and-this"));

        filter.filter(exchange, chain).block(Duration.ofSeconds(5));

        HttpHeaders seen = chain.calls.get(0).getRequest().getHeaders();
        List<String> spellings = seen.keySet().stream()
                .filter(Constants.REQUEST_HEADER_TRACE_ID::equalsIgnoreCase).toList();
        assertEquals("one spelling of the name", Collections.singletonList(Constants.REQUEST_HEADER_TRACE_ID), spellings);
        assertEquals("the caller's id, alone", Collections.singletonList("caller-chosen-id"),
                seen.get(Constants.REQUEST_HEADER_TRACE_ID));
        // the incoming request is never written to: it still carries everything the caller sent
        assertEquals(Arrays.asList("caller-chosen-id", "also-sent", "and-this"),
                exchange.getRequest().getHeaders().get(Constants.REQUEST_HEADER_TRACE_ID));
    }

    /**
     * A value that must never reach a log line — a line break, a bracket, a space, an over-long or
     * an empty one, or several ids a proxy joined with commas — is replaced by a fresh id, and the
     * replacement is what rides on: the caller's own id is honoured only when it is shaped like one.
     */
    @Test
    public void aMalformedTraceIdFromTheCallerIsReplacedByAFreshOne() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        for (String value : new String[]{"abc\r\n[INFO ] [main] forged", "with space", "x".repeat(65), "",
                "[traceId]", "a,b"}) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/demo")
                    .remoteAddress(new InetSocketAddress("203.0.113.7", 34567))
                    .header(Constants.REQUEST_HEADER_TRACE_ID, value));

            filter.filter(exchange, chain).block(Duration.ofSeconds(5));

            String traceId = chain.calls.get(chain.calls.size() - 1).getRequest()
                    .getHeaders().getFirst(Constants.REQUEST_HEADER_TRACE_ID);
            assertNotEquals(value, traceId);
            assertTrue(value + " was replaced by " + traceId, traceId.matches(UUID));
            assertEquals(Collections.singletonList(traceId),
                    chain.calls.get(chain.calls.size() - 1).getRequest().getHeaders().get(Constants.REQUEST_HEADER_TRACE_ID));
        }
    }

    /**
     * One id end to end: the id the caller brought is on the access line, on the routed request,
     * back on the answer, and on the closing line — so a caller that reports its id finds every line
     * of the call, at the gateway and (through the MDC binding) behind it.
     */
    @Test
    public void theCallersTraceIdRunsThroughBothLinesTheRoutedRequestAndTheAnswer() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        AtomicReference<ServerWebExchange> routed = new AtomicReference<>();
        GatewayFilterChain answering = passing -> {
            routed.set(passing);
            passing.getResponse().setStatusCode(HttpStatus.OK);
            return passing.getResponse().writeWith(Mono.just(
                    passing.getResponse().bufferFactory().wrap("ok".getBytes(StandardCharsets.UTF_8))));
        };
        try (CapturedLines lines = CapturedLines.attach()) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/x")
                    .remoteAddress(new InetSocketAddress("10.9.9.9", 34567))
                    .header(Constants.REQUEST_HEADER_TRACE_ID, "order-4711"));

            filter.filter(exchange, answering).block(Duration.ofSeconds(5));

            assertEquals(Collections.singletonList("order-4711"),
                    routed.get().getRequest().getHeaders().get(Constants.REQUEST_HEADER_TRACE_ID));
            assertEquals("and the caller gets its own id back", "order-4711",
                    exchange.getResponse().getHeaders().getFirst(Constants.REQUEST_HEADER_TRACE_ID));
            List<String> messages = lines.messages();
            assertEquals(messages.toString(), 2, messages.size());
            assertTrue(messages.get(0), messages.get(0).endsWith("method : POST, traceId : order-4711"));
            assertTrue(messages.get(1), messages.get(1).matches("access api completed, client : 10\\.9\\.9\\.9, path : /api/x, "
                    + "method : POST, status : 200, cost : \\d+\\.\\d{3} s, signal : onComplete, traceId : order-4711"));
        }
    }

    @Test
    public void everyRequestGetsItsOwnTraceId() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            FakeExchange exchange = exchange("POST", "/api/demo", "203.0.113.7");
            filter.filter(exchange, chain).block(Duration.ofSeconds(5));
            ids.add(chain.calls.get(i).getRequest().getHeaders().getFirst(Constants.REQUEST_HEADER_TRACE_ID));
        }
        assertEquals("one id per request", 50, ids.size());
    }

    /** The caller gets the id back with the answer, so a report of a failing call can name it. */
    @Test
    public void theCallerGetsTheTraceIdBackWithTheAnswer() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/demo")
                .remoteAddress(new InetSocketAddress("203.0.113.7", 34567)));
        AtomicReference<ServerWebExchange> routed = new AtomicReference<>();
        GatewayFilterChain answering = passing -> {
            routed.set(passing);
            return passing.getResponse().writeWith(Mono.just(
                    passing.getResponse().bufferFactory().wrap("ok".getBytes(StandardCharsets.UTF_8))));
        };

        filter.filter(exchange, answering).block(Duration.ofSeconds(5));

        assertTrue(exchange.getResponse().isCommitted());
        assertEquals("the response carries the id the routed request carried",
                routed.get().getRequest().getHeaders().getFirst(Constants.REQUEST_HEADER_TRACE_ID),
                exchange.getResponse().getHeaders().getFirst(Constants.REQUEST_HEADER_TRACE_ID));
    }

    /**
     * The two lines of one request: the access line when it is let through, and the line that
     * closes it — the same id on both, and on the closing one what the access line cannot know:
     * the status and the seconds it took.
     */
    @Test
    public void accessAndCompletionLinesShareTheTraceIdAndCloseWithStatusAndCost() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/bps_is_new_merchant")
                .remoteAddress(new InetSocketAddress("10.6.144.70", 34567)));
        AtomicReference<ServerWebExchange> routed = new AtomicReference<>();
        GatewayFilterChain answering = passing -> {
            routed.set(passing);
            passing.getResponse().setStatusCode(HttpStatus.OK);
            return passing.getResponse().writeWith(Mono.just(
                    passing.getResponse().bufferFactory().wrap("ok".getBytes(StandardCharsets.UTF_8))));
        };

        try (CapturedLines lines = CapturedLines.attach()) {
            filter.filter(exchange, answering).block(Duration.ofSeconds(5));

            List<ILoggingEvent> events = lines.events();
            assertEquals(lines.messages().toString(), 2, events.size());
            String access = events.get(0).getFormattedMessage();
            assertEquals(Level.INFO, events.get(0).getLevel());
            assertTrue(access, access.startsWith(
                    "access api from client : 10.6.144.70, path : /api/bps_is_new_merchant, method : POST, traceId : "));
            Matcher tail = TRACE_ID_TAIL.matcher(access);
            assertTrue(access, tail.find());
            String traceId = tail.group(1);
            assertEquals("the id on the lines is the one on the routed request",
                    traceId, routed.get().getRequest().getHeaders().getFirst(Constants.REQUEST_HEADER_TRACE_ID));
            String done = events.get(1).getFormattedMessage();
            assertEquals(Level.INFO, events.get(1).getLevel());
            assertTrue(done, done.matches("access api completed, client : 10\\.6\\.144\\.70, path : /api/bps_is_new_merchant, "
                    + "method : POST, status : 200, cost : \\d+\\.\\d{3} s, signal : onComplete, traceId : " + traceId));
        }
    }

    /** A refused request is closed the same way: its refusal line and its completion line share the id. */
    @Test
    public void aRefusedRequestIsClosedUnderTheSameTraceId() throws Exception {
        firewall.loaded = true;
        firewall.accessible = false;
        try (CapturedLines lines = CapturedLines.attach()) {
            FakeExchange exchange = exchange("POST", "/api/x", "10.9.9.9");
            filter.filter(exchange, chain).block(Duration.ofSeconds(5));

            List<String> messages = lines.messages();
            assertEquals(messages.toString(), 2, messages.size());
            assertTrue(messages.get(0), messages.get(0).startsWith(
                    "Forbidden access for client : 10.9.9.9, path : /api/x, method : POST, traceId : "));
            Matcher tail = TRACE_ID_TAIL.matcher(messages.get(0));
            assertTrue(messages.get(0), tail.find());
            assertTrue(messages.get(1), messages.get(1).matches("access api completed, client : 10\\.9\\.9\\.9, path : /api/x, "
                    + "method : POST, status : 403, cost : \\d+\\.\\d{3} s, signal : onComplete, traceId : " + tail.group(1)));
        }
    }

    /**
     * A chain that fails still closes the request — with a WARN line, the level the async appenders
     * never drop — and the failure itself still reaches Spring Cloud Gateway's error handling.
     */
    @Test
    public void aFailingChainClosesTheRequestWithAWarnLineAndTheFailureStillPropagates() throws Exception {
        firewall.loaded = true;
        firewall.accessible = true;
        GatewayFilterChain failing = passing -> Mono.error(new IllegalStateException("downstream down"));
        try (CapturedLines lines = CapturedLines.attach()) {
            FakeExchange exchange = exchange("POST", "/api/x", "10.9.9.9");
            try {
                filter.filter(exchange, failing).block(Duration.ofSeconds(5));
                fail("the failure must reach Spring Cloud Gateway's error handling");
            } catch (RuntimeException expected) {
                // rethrown by block(), as before the completion line existed
            }

            List<ILoggingEvent> events = lines.events();
            assertEquals(lines.messages().toString(), 2, events.size());
            Matcher tail = TRACE_ID_TAIL.matcher(events.get(0).getFormattedMessage());
            assertTrue(tail.find());
            String done = events.get(1).getFormattedMessage();
            assertEquals(Level.WARN, events.get(1).getLevel());
            assertTrue(done, done.matches("access api completed, client : 10\\.9\\.9\\.9, path : /api/x, method : POST, "
                    + "status : -, cost : \\d+\\.\\d{3} s, signal : onError, traceId : " + tail.group(1)));
        }
    }

    /** Seconds with three decimals and a point — the same in every locale, so the logs stay greppable. */
    @Test
    public void elapsedSecondsAreWrittenWithAPointInEveryLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY); // German writes a decimal with a comma
            assertEquals("0.000", ClientAddressFilter.elapsedSeconds(System.nanoTime()));
            String oneAndAHalf = ClientAddressFilter.elapsedSeconds(System.nanoTime() - 1_500_000_000L);
            assertTrue(oneAndAHalf, oneAndAHalf.startsWith("1.50"));
        } finally {
            Locale.setDefault(previous);
        }
    }

    /* ---------------------------------- helpers ---------------------------------- */

    /**
     * What {@code ClientAddressFilter}'s logger prints while attached; detached on close. The
     * logger's level is pinned to INFO while attached: a Spring context started earlier in the
     * suite with {@code logging.level.root=WARN} reconfigures the global Logback context for good
     * (ManagementPortIsolationTest), and the access lines this capture is for are INFO.
     */
    private static final class CapturedLines implements AutoCloseable {

        private static final Logger LOGGER = (Logger) LoggerFactory.getLogger(ClientAddressFilter.class);
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        private final Level previousLevel = LOGGER.getLevel();

        static CapturedLines attach() {
            CapturedLines captured = new CapturedLines();
            LOGGER.setLevel(Level.INFO);
            captured.appender.start();
            LOGGER.addAppender(captured.appender);
            return captured;
        }

        List<ILoggingEvent> events() {
            return new ArrayList<>(appender.list);
        }

        List<String> messages() {
            List<String> messages = new ArrayList<>();
            for (ILoggingEvent event : events()) {
                messages.add(event.getFormattedMessage());
            }
            return messages;
        }

        @Override
        public void close() {
            LOGGER.detachAppender(appender);
            appender.stop();
            LOGGER.setLevel(previousLevel);
        }
    }

    private void inject(String name, Object value) throws Exception {
        Field field = ClientAddressFilter.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(filter, value);
    }

    private FakeExchange exchange(String method, String path, String remoteIp) {
        return new FakeExchange(method, path, remoteIp);
    }

    private static class FakeFirewallService extends FirewallFilterService {
        boolean loaded;
        boolean accessible;
        int refreshCalls;
        final List<String> canAccessCalls = new CopyOnWriteArrayList<>();
        RuntimeException throwOnCanAccess;
        RuntimeException throwOnRefresh;

        @Override
        public boolean isLoaded() {
            return loaded;
        }

        @Override
        public boolean canAccess(String address) {
            canAccessCalls.add(address);
            if (null != throwOnCanAccess) {
                throw throwOnCanAccess;
            }
            return accessible;
        }

        @Override
        public void refresh() {
            refreshCalls++;
            if (null != throwOnRefresh) {
                throw throwOnRefresh;
            }
        }
    }

    private static class RecordingChain implements GatewayFilterChain {
        final List<ServerWebExchange> calls = new CopyOnWriteArrayList<>();

        @Override
        public Mono<Void> filter(ServerWebExchange exchange) {
            calls.add(exchange);
            return Mono.empty();
        }
    }

    /* Hand-written reactive request: only what ClientAddressFilter touches. */
    private static class FakeRequest implements ServerHttpRequest {
        private final HttpMethod method;
        private final URI uri;
        private final HttpHeaders headers = new HttpHeaders();
        private final InetSocketAddress remoteAddress;

        FakeRequest(HttpMethod method, URI uri, InetSocketAddress remoteAddress) {
            this.method = method;
            this.uri = uri;
            this.remoteAddress = remoteAddress;
        }

        @Override
        public String getId() {
            return "test-1";
        }

        @Override
        public HttpMethod getMethod() {
            return method;
        }

        @Override
        public URI getURI() {
            return uri;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }

        @Override
        public Map<String, Object> getAttributes() {
            return new HashMap<>();
        }

        @Override
        public Flux<DataBuffer> getBody() {
            return Flux.empty();
        }

        @Override
        public RequestPath getPath() {
            return RequestPath.parse(uri, "");
        }

        @Override
        public MultiValueMap<String, String> getQueryParams() {
            return new LinkedMultiValueMap<>();
        }

        @Override
        public MultiValueMap<String, org.springframework.http.HttpCookie> getCookies() {
            return new LinkedMultiValueMap<>();
        }

        @Override
        public InetSocketAddress getRemoteAddress() {
            return remoteAddress;
        }

        @Override
        public Builder mutate() {
            return new FakeRequestBuilder(this);
        }
    }

    /** Like the real builder: the edits land on a copy and {@link #build()} answers a new request. */
    private static class FakeRequestBuilder implements ServerHttpRequest.Builder {
        private final FakeRequest delegate;
        private final HttpHeaders headers = new HttpHeaders();

        FakeRequestBuilder(FakeRequest delegate) {
            this.delegate = delegate;
            headers.putAll(delegate.getHeaders());
        }

        @Override
        public ServerHttpRequest.Builder method(HttpMethod httpMethod) {
            return this;
        }

        @Override
        public ServerHttpRequest.Builder uri(URI uri) {
            return this;
        }

        @Override
        public ServerHttpRequest.Builder path(String path) {
            return this;
        }

        @Override
        public ServerHttpRequest.Builder contextPath(String contextPath) {
            return this;
        }

        @Override
        public ServerHttpRequest.Builder header(String headerName, String... headerValues) {
            headers.put(headerName, new java.util.ArrayList<>(java.util.Arrays.asList(headerValues)));
            return this;
        }

        @Override
        public ServerHttpRequest.Builder headers(Consumer<HttpHeaders> headersConsumer) {
            headersConsumer.accept(headers);
            return this;
        }

        @Override
        public ServerHttpRequest.Builder sslInfo(org.springframework.http.server.reactive.SslInfo sslInfo) {
            return this;
        }

        @Override
        public ServerHttpRequest.Builder remoteAddress(InetSocketAddress remoteAddress) {
            return this;
        }

        @Override
        public ServerHttpRequest build() {
            FakeRequest built = new FakeRequest(delegate.getMethod(), delegate.getURI(), delegate.getRemoteAddress());
            built.headers.putAll(headers);
            return built;
        }
    }

    private static class FakeResponse implements ServerHttpResponse {
        private HttpStatusCode statusCode;
        private final HttpHeaders headers = new HttpHeaders();
        private final StringBuilder body = new StringBuilder();
        private boolean committed;

        @Override
        public boolean setStatusCode(HttpStatusCode status) {
            this.statusCode = status;
            return true;
        }

        @Override
        public HttpStatusCode getStatusCode() {
            return statusCode;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }

        @Override
        public MultiValueMap<String, ResponseCookie> getCookies() {
            return new LinkedMultiValueMap<>();
        }

        @Override
        public void addCookie(ResponseCookie cookie) {
        }

        @Override
        public DefaultDataBufferFactory bufferFactory() {
            return DefaultDataBufferFactory.sharedInstance;
        }

        @Override
        public void beforeCommit(Supplier<? extends Mono<Void>> action) {
        }

        @Override
        public boolean isCommitted() {
            return committed;
        }

        @Override
        public Mono<Void> writeWith(Publisher<? extends DataBuffer> bodyPublisher) {
            return Flux.from(bodyPublisher).doOnNext(buffer -> {
                byte[] bytes = new byte[buffer.readableByteCount()];
                buffer.read(bytes);
                body.append(new String(bytes, StandardCharsets.UTF_8));
            }).doOnComplete(() -> committed = true).then();
        }

        @Override
        public Mono<Void> writeAndFlushWith(Publisher<? extends Publisher<? extends DataBuffer>> bodyWithFlush) {
            return Flux.from(bodyWithFlush).flatMap(this::writeWith).then();
        }

        @Override
        public Mono<Void> setComplete() {
            committed = true;
            return Mono.empty();
        }

        String getBody() {
            return body.toString();
        }
    }

    private static class FakeExchange implements ServerWebExchange {
        private final FakeRequest request;
        private final FakeResponse response = new FakeResponse();

        FakeExchange(String method, String path, String remoteIp) {
            URI uri = URI.create("http://" + remoteIp + ":8080" + path);
            this.request = new FakeRequest(HttpMethod.valueOf(method), uri,
                    new InetSocketAddress(remoteIp, 34567));
        }

        FakeExchange(FakeRequest request) {
            this.request = request;
        }

        @Override
        public ServerHttpRequest getRequest() {
            return request;
        }

        @Override
        public FakeResponse getResponse() {
            return response;
        }

        @Override
        public Map<String, Object> getAttributes() {
            return new HashMap<>();
        }

        @Override
        public Mono<org.springframework.web.server.WebSession> getSession() {
            return Mono.empty();
        }

        @Override
        public <T extends Principal> Mono<T> getPrincipal() {
            return Mono.empty();
        }

        @Override
        public Mono<MultiValueMap<String, String>> getFormData() {
            return Mono.empty();
        }

        @Override
        public Mono<MultiValueMap<String, org.springframework.http.codec.multipart.Part>> getMultipartData() {
            return Mono.empty();
        }

        @Override
        public LocaleContext getLocaleContext() {
            return () -> java.util.Locale.US;
        }

        @Override
        public org.springframework.context.ApplicationContext getApplicationContext() {
            return null;
        }

        @Override
        public boolean isNotModified() {
            return false;
        }

        @Override
        public boolean checkNotModified(java.time.Instant lastModified) {
            return false;
        }

        @Override
        public boolean checkNotModified(String etag) {
            return false;
        }

        @Override
        public boolean checkNotModified(String etag, java.time.Instant lastModified) {
            return false;
        }

        @Override
        public String transformUrl(String url) {
            return url;
        }

        @Override
        public void addUrlTransformer(Function<String, String> transformer) {
        }

        @Override
        public String getLogPrefix() {
            return "";
        }

        @Override
        public Builder mutate() {
            return new FakeExchangeBuilder(this);
        }
    }

    private static class FakeExchangeBuilder implements ServerWebExchange.Builder {
        private final FakeExchange delegate;
        private ServerHttpRequest request;

        FakeExchangeBuilder(FakeExchange delegate) {
            this.delegate = delegate;
        }

        @Override
        public ServerWebExchange.Builder request(Consumer<ServerHttpRequest.Builder> requestBuilderConsumer) {
            ServerHttpRequest.Builder builder = delegate.getRequest().mutate();
            requestBuilderConsumer.accept(builder);
            this.request = builder.build();
            return this;
        }

        @Override
        public ServerWebExchange.Builder request(ServerHttpRequest serverHttpRequest) {
            this.request = serverHttpRequest;
            return this;
        }

        @Override
        public ServerWebExchange.Builder response(ServerHttpResponse serverHttpResponse) {
            return this;
        }

        @Override
        public ServerWebExchange.Builder principal(Mono<Principal> principalMono) {
            return this;
        }

        @Override
        public ServerWebExchange build() {
            // like the real builder: a new exchange carrying a new request — never a write
            // through to the incoming one
            ServerHttpRequest source = null != request ? request : delegate.getRequest();
            FakeRequest carried = new FakeRequest(source.getMethod(), source.getURI(),
                    source.getRemoteAddress());
            carried.headers.putAll(source.getHeaders());
            return new FakeExchange(carried);
        }
    }
}
