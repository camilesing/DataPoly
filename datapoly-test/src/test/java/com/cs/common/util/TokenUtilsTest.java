// Copyright tang.  All rights reserved.
// Use of this source code is governed by a BSD-style license
package com.cs.common.util;

import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import org.junit.*;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.*;
import java.util.*;

public class TokenUtilsTest {

    /** The key of the query-param switch in the container's Environment. */
    private static final String QUERY_PARAM_SWITCH = "datapoly.security.token-query-param-enabled";

    /** What the test runs against: "no container" unless a test installs one; closed after every test. */
    private Registration spring;

    @Before
    public void setUp() {
        spring = HutoolSpringStub.installNone();
    }

    @After
    public void tearDown() {
        spring.close();
    }

    private static HttpServletRequest request(Map<String, String> headers, Map<String, String> queryParams) {
        Map<String, String[]> params = new HashMap<>();
        queryParams.forEach((k, v) -> params.put(k, new String[]{v}));
        return (HttpServletRequest) Proxy.newProxyInstance(TokenUtilsTest.class.getClassLoader(),
                new Class[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getHeader".equals(name)) {
                        return headers.get((String) args[0]);
                    }
                    if ("getParameter".equals(name)) {
                        String[] values = params.get((String) args[0]);
                        return (null == values || 0 == values.length) ? null : values[0];
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    if ("toString".equals(name)) {
                        return "stubHttpServletRequest";
                    }
                    return null;
                });
    }

    /** Installs a container whose Environment answers the query-param switch with the given value. */
    private void installEnvironment(String propertyValue) {
        spring = HutoolSpringStub.install(HutoolSpringStub.environment(
                Collections.singletonMap(QUERY_PARAM_SWITCH, propertyValue)));
    }

    /**
     * Same as {@link #installEnvironment(String)} but the container's Environment has no such property
     * (property explicitly unset in the container).
     */
    private void installEnvironmentReturningNullProperty() {
        spring = HutoolSpringStub.install(HutoolSpringStub.environment(Collections.emptyMap()));
    }

    @Test
    public void bearerHeaderTokenWins() throws Exception {
        installEnvironment("true");
        HttpServletRequest request = request(
                Collections.singletonMap("Authorization", "Bearer header-token"),
                Collections.singletonMap("token", "query-token"));
        Assert.assertEquals("header-token", TokenUtils.getRequestToken(request));
    }

    @Test
    public void queryTokenRejectedWithoutSpringContext() {
        // No Spring container (plain unit test / uninitialized): falls back to the safe default, query token disabled
        HttpServletRequest request = request(Collections.emptyMap(), Collections.singletonMap("token", "query-token"));
        Assert.assertNull(TokenUtils.getRequestToken(request));
    }

    @Test
    public void queryTokenAcceptedWhenCompatibilitySwitchEnabled() throws Exception {
        installEnvironment("true");
        HttpServletRequest request = request(Collections.emptyMap(), Collections.singletonMap("token", "query-token"));
        Assert.assertEquals("query-token", TokenUtils.getRequestToken(request));
    }

    @Test
    public void queryTokenRejectedWhenSwitchExplicitlyDisabled() throws Exception {
        installEnvironment("false");
        HttpServletRequest request = request(Collections.emptyMap(), Collections.singletonMap("token", "query-token"));
        Assert.assertNull(TokenUtils.getRequestToken(request));
    }

    @Test
    public void malformedAuthorizationHeaderDoesNotFallBackToQuery() throws Exception {
        // A non-Bearer Authorization header does not trigger query fallback (existing behavior)
        installEnvironment("true");
        HttpServletRequest request = request(
                Collections.singletonMap("Authorization", "Basic abcdef"),
                Collections.singletonMap("token", "query-token"));
        Assert.assertNull(TokenUtils.getRequestToken(request));
    }

    @Test
    public void lowerCaseBearerSchemeIsAccepted() throws Exception {
        // the scheme check is case-insensitive on purpose ("bearer" is legal per RFC 6750)
        HttpServletRequest request = request(
                Collections.singletonMap("Authorization", "bearer lower-case-token"),
                Collections.emptyMap());
        Assert.assertEquals("lower-case-token", TokenUtils.getRequestToken(request));
    }

    @Test
    public void authorizationHeaderWithoutSecondPartYieldsNull() throws Exception {
        installEnvironment("true");
        HttpServletRequest request = request(
                Collections.singletonMap("Authorization", "Bearer"),
                Collections.singletonMap("token", "query-token"));
        // malformed header ("Bearer" alone) is no Bearer pair and blocks the query fallback
        Assert.assertNull(TokenUtils.getRequestToken(request));
    }

    @Test
    public void queryTokenDisabledWhenPropertyMissingInContainer() throws Exception {
        // a present Spring context whose Environment answers null falls back to the default (off)
        installEnvironmentReturningNullProperty();
        HttpServletRequest request = request(Collections.emptyMap(),
                Collections.singletonMap("token", "query-token"));
        Assert.assertNull(TokenUtils.getRequestToken(request));
    }

    @Test
    public void queryTokenDisabledForBlankPropertyValue() throws Exception {
        // empty string is treated as "not configured": the safe default (off) applies
        installEnvironment("");
        HttpServletRequest request = request(Collections.emptyMap(),
                Collections.singletonMap("token", "query-token"));
        Assert.assertNull(TokenUtils.getRequestToken(request));
    }

    @Test
    public void queryTokenEnabledValueIsTrimmed() throws Exception {
        // surrounding whitespace must not break the boolean parsing
        installEnvironment(" true ");
        HttpServletRequest request = request(Collections.emptyMap(),
                Collections.singletonMap("token", "query-token"));
        Assert.assertEquals("query-token", TokenUtils.getRequestToken(request));
    }

    @Test
    public void generatedTokenIsMd5HexOfGivenSeed() throws Exception {
        Constructor<TokenUtils> constructor = TokenUtils.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        Assert.assertNotNull("utility class must stay constructible for its own class instance",
                constructor.newInstance());

        Method md5 = TokenUtils.class.getDeclaredMethod("generateValue", String.class);
        md5.setAccessible(true);
        // MD5("abc"), lowercase hex
        Assert.assertEquals("900150983cd24fb0d6963f7d28e17f72", md5.invoke(null, "abc"));
    }

    @Test
    public void randomTokenHasMd5ShapeAndAdvertisedLength() {
        String token = TokenUtils.generateValue();
        Assert.assertNotNull(token);
        Assert.assertTrue("token must be lowercase md5 hex: " + token,
                token.matches("[0-9a-f]{32}"));
        Assert.assertEquals(32, TokenUtils.getTokenStringLength());
    }

}
