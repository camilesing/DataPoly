// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import com.cs.common.exception.*;
import com.cs.deploy.ConfigFiles;
import com.cs.manager.WarnLogCapture;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.*;
import org.springframework.beans.factory.annotation.Value;

import static com.cs.testing.ReflectionTestSupport.fieldValue;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class LoginGuardTest {

    private LoginGuard guard;

    @Before
    public void setUp() {
        guard = new LoginGuard();
    }

    @Test
    public void checkAllowedUnderLimit() {
        for (int i = 0; i < 10; i++) {
            guard.checkAllowed("admin", "10.0.0.1");
        }
    }

    /**
     * The thresholds as shipped, pinned at the boundary: the @Value fallback (what a context without the
     * yaml lands on), the field initializer and — where the key is written down at all — the yaml default
     * are one number each, and the window admits exactly that many calls before the next one is refused.
     *
     * <p>AGENTS.md and docs/{zh,en}/agents-notes.md state these numbers; a deliberate change of the
     * default moves this test and the docs with it.</p>
     */
    @Test
    public void shippedThresholdsAgreeAcrossYamlFallbackAndFieldAndBoundTheWindow() throws Exception {
        LoginGuard fresh = new LoginGuard();
        Assert.assertEquals(10, fresh.rateLimitPerMinute);
        Assert.assertEquals(5, fresh.failLockThreshold);
        Assert.assertEquals(300L, fresh.failLockSeconds);
        Assert.assertEquals(10000, fresh.maxTrackSize);

        // the three keys a deployment is meant to see; max-track-size is the code fallback alone
        Map<String, Object> yaml = ConfigFiles.yaml(ConfigFiles.applicationYaml("datapoly-manager"));
        for (String[] setting : new String[][]{
                {"rateLimitPerMinute", "datapoly.manager.login.rate-limit-per-minute"},
                {"failLockThreshold", "datapoly.manager.login.fail-lock-threshold"},
                {"failLockSeconds", "datapoly.manager.login.fail-lock-seconds"},
                {"maxTrackSize", "datapoly.manager.login.max-track-size"}}) {
            Field field = LoginGuard.class.getDeclaredField(setting[0]);
            String fallback = fallbackOf(field.getAnnotation(Value.class).value());
            Assert.assertEquals(setting[0] + ": the field initializer is the @Value fallback",
                    String.valueOf(field.get(fresh)), fallback);
            Object written = yaml.get(setting[1]);
            if (setting[0].equals("maxTrackSize")) {
                Assert.assertNull("max-track-size has no yaml key of its own", written);
            } else {
                Assert.assertEquals(setting[0] + ": the yaml default is the @Value fallback", fallback,
                        fallbackOf(String.valueOf(written)));
            }
        }

        for (int i = 0; i < fresh.rateLimitPerMinute; i++) {
            guard.checkAllowed("admin", "10.0.0.1");
        }
        try {
            guard.checkAllowed("admin", "10.0.0.1");
            Assert.fail("the call after a full window must be refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
    }

    /** The default part of a NAME:default placeholder. */
    private static String fallbackOf(String placeholder) {
        int colon = placeholder.indexOf(':', placeholder.indexOf("$") + 1);
        Assert.assertTrue("a placeholder with a default: " + placeholder, placeholder.startsWith("$" + "{") && colon > 0);
        return placeholder.substring(colon + 1, placeholder.length() - 1);
    }

    @Test
    public void rateLimitedBeyondLimitPerMinute() {
        guard.rateLimitPerMinute = 3;
        guard.checkAllowed("admin", "10.0.0.1");
        guard.checkAllowed("admin", "10.0.0.1");
        guard.checkAllowed("admin", "10.0.0.1");
        try {
            guard.checkAllowed("admin", "10.0.0.1");
            Assert.fail("expected rate limited exception");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
    }

    @Test
    public void lockedAfterConsecutiveFailures() {
        guard.failLockThreshold = 3;
        for (int i = 0; i < 3; i++) {
            guard.recordFailure("admin", "10.0.0.1");
        }
        try {
            guard.checkAllowed("admin", "10.0.0.1");
            Assert.fail("expected locked exception");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
    }

    @Test
    public void recordSuccessClearsLock() {
        guard.failLockThreshold = 2;
        guard.recordFailure("admin", "10.0.0.1");
        guard.recordFailure("admin", "10.0.0.1");
        guard.recordSuccess("admin", "10.0.0.1");
        guard.checkAllowed("admin", "10.0.0.1");
    }

    /**
     * Regression: pruning must delete EXPIRED entries and keep ACTIVE lockouts.
     * The old inverted condition (!isExpired) let an attacker flush live locks by
     * pushing the tracking maps over max-track-size with junk usernames.
     */
    @Test
    public void pruneKeepsActiveLocks() {
        guard.failLockThreshold = 3;
        guard.maxTrackSize = 2;
        for (int i = 0; i < 3; i++) {
            guard.recordFailure("victim", "10.0.0.1");
        }
        // junk keys push failStates over maxTrackSize so the next checkAllowed triggers pruning
        for (int i = 0; i < 5; i++) {
            guard.recordFailure("junk" + i, "10.0.0.2");
        }
        try {
            guard.checkAllowed("victim", "10.0.0.1");
            Assert.fail("active lock must survive pruning");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
    }

    @Test
    public void subThresholdFailuresDoNotLock() {
        guard.failLockThreshold = 3;
        guard.recordFailure("admin", "10.0.0.1");
        guard.recordFailure("admin", "10.0.0.1");
        // recorded failures below the threshold exist in failStates, but the user is not locked
        guard.checkAllowed("admin", "10.0.0.1");
    }

    @Test
    public void blankIdentityFallsBackToTheDashBucket() {
        // null/blank username and address collapse to "-@-": one shared bucket, still enforced
        guard.checkAllowed(null, null);
        guard.checkAllowed("  ", null);

        guard.failLockThreshold = 1;
        guard.recordFailure(null, null);
        try {
            guard.checkAllowed(null, null);
            Assert.fail("expected locked exception in dash bucket");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
        // recordSuccess clears that bucket again
        guard.recordSuccess(null, null);
        guard.checkAllowed(null, null);
    }

    /**
     * Regression: the account lookup is `username = ?`, which under MySQL's default collation matches
     * case- and accent-insensitively and ignores trailing spaces — Admin, aDmin, "admin " and "admín"
     * are one account. Each spelling used to get a bucket of its own, i.e. its own lockout budget.
     */
    @Test
    public void lockoutIsSharedAcrossSpellingsOfOneAccount() {
        guard.failLockThreshold = 3;
        guard.recordFailure("Admin", "10.0.0.1");
        guard.recordFailure("aDmin", "10.0.0.1");
        guard.recordFailure("admin ", "10.0.0.1");

        for (String spelling : new String[]{"admin", "ADMIN", "Admín", "admin  "}) {
            try {
                guard.checkAllowed(spelling, "10.0.0.1");
                Assert.fail("expected the shared bucket to stay locked for '" + spelling + "'");
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
            }
        }
    }

    @Test
    public void rateLimitCountsSpellingsOfOneAccountTogether() {
        guard.rateLimitPerMinute = 2;
        guard.checkAllowed("admin", "10.0.0.1");
        guard.checkAllowed("Admín", "10.0.0.1");
        try {
            guard.checkAllowed("ADMIN", "10.0.0.1");
            Assert.fail("expected rate limited exception");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
    }

    @Test
    public void successUnderAnySpellingClearsTheSharedBucket() {
        guard.failLockThreshold = 1;
        guard.recordFailure("Admin", "10.0.0.1");
        guard.recordSuccess("ADMIN ", "10.0.0.1");
        guard.checkAllowed("admin", "10.0.0.1");
    }

    /**
     * The prune pass sweeps rate windows too: windows older than the 60s window go, fresh ones
     * stay; and when rateWindows itself is the map over the limit the sweep still runs.
     */
    @Test
    public void pruneSweepsStaleRateWindowsAndExpiredFailStates() throws Exception {
        guard.maxTrackSize = 0; // any entry count exceeds the limit: every checkAllowed prunes
        guard.failLockThreshold = 2;
        guard.failLockSeconds = 1; // expiry quiet-window of one second

        Map<String, LoginGuard.RateWindow> rateWindows = rateWindows();
        Map<String, LoginGuard.FailState> failStates = failStates();

        long now = System.currentTimeMillis();
        rateWindows.put("stale@1.1.1.1", new LoginGuard.RateWindow(now - 120_000L));
        rateWindows.put("fresh@1.1.1.1", new LoginGuard.RateWindow(now));

        guard.recordFailure("quiet", "2.2.2.2"); // one failure, below threshold, then silence
        LoginGuard.FailState quiet = failStates.get("quiet@2.2.2.2");
        quiet.lastFailAtMs = now - 10_000L; // quiet longer than the lock window: expired

        guard.recordFailure("victim", "3.3.3.3"); // locked → must survive the sweep
        guard.recordFailure("victim", "3.3.3.3");

        guard.checkAllowed("other", "4.4.4.4"); // triggers the prune pass

        Assert.assertFalse("stale rate window must be swept", rateWindows.containsKey("stale@1.1.1.1"));
        Assert.assertTrue("fresh rate window must stay", rateWindows.containsKey("fresh@1.1.1.1"));
        Assert.assertFalse("expired fail state must be swept", failStates.containsKey("quiet@2.2.2.2"));
        Assert.assertTrue("locked fail state must stay", failStates.containsKey("victim@3.3.3.3"));
    }

    @Test
    public void windowOlderThanAMinuteRestartsTheCount() throws Exception {
        Map<String, LoginGuard.RateWindow> rateWindows = rateWindows();
        rateWindows.put("admin@10.0.0.1", new LoginGuard.RateWindow(System.currentTimeMillis() - 120_000L));
        guard.rateLimitPerMinute = 1;
        // the stored window is past 60s: this call opens a fresh window (count=1, allowed)
        // instead of incrementing the stale one to 2 and rejecting
        guard.checkAllowed("admin", "10.0.0.1");
    }

    // ------------------------------------------------------------------
    // log forgery
    // ------------------------------------------------------------------

    /** The log-safe form: no line break survives, and the rest is cut to the 64 characters the log shows. */
    @Test
    public void logSafeRemovesLineBreaksAndCapsTheLength() {
        Assert.assertEquals("adminEVIL injected", LoginGuard.logSafe("admin\r\nEVIL\n injected"));
        Assert.assertEquals("", LoginGuard.logSafe("\r\n"));
        Assert.assertEquals("10.0.0.1", LoginGuard.logSafe("10.0.0.1"));
        Assert.assertNull(LoginGuard.logSafe(null));

        String longName = String.join("", Collections.nCopies(200, "x"));
        Assert.assertEquals(64, LoginGuard.logSafe(longName).length());
        Assert.assertEquals(longName.substring(0, 64), LoginGuard.logSafe(longName));

        // the breaks go before the cut, so nothing cut off the end can smuggle one in
        String tricky = String.join("", Collections.nCopies(63, "x")) + "\r\nFORGED";
        String safe = LoginGuard.logSafe(tricky);
        Assert.assertEquals(64, safe.length());
        Assert.assertFalse(safe, safe.contains("\n") || safe.contains("\r"));
    }

    /**
     * Regression: the username is the caller's choice and the logback pattern prints {@code %msg}
     * unescaped, so a name with CR/LF in it could forge log lines (a fake lock notice, or a blank
     * line hiding the real one). Both of the guard's own log lines go through log-safe values.
     */
    @Test
    public void theGuardsLogLinesCannotBeForgedThroughUsernameOrAddress() {
        WarnLogCapture captured = WarnLogCapture.attach(LoginGuard.class);
        try {
            guard.rateLimitPerMinute = 1;
            guard.checkAllowed("admin\r\n[INFO ] forged line", "10.0.0.1\n[WARN ] forged");
            try {
                guard.checkAllowed("admin\r\n[INFO ] forged line", "10.0.0.1\n[WARN ] forged");
                Assert.fail("expected rate limited exception");
            } catch (CommonException expected) {
                Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, expected.getCode());
            }
            guard.failLockThreshold = 1;
            guard.recordFailure("victim\r\nFORGED", "10.0.0.2\rFORGED");

            List<String> messages = captured.messages();
            Assert.assertEquals(2, messages.size());
            for (String message : messages) {
                Assert.assertFalse(message, message.contains("\n") || message.contains("\r"));
            }
            Assert.assertTrue(messages.get(0), messages.get(0).contains("Login rate limited, key:admin[info ] forged line@10.0.0.1[WARN ] forged"));
            Assert.assertTrue(messages.get(1), messages.get(1).contains("Login locked for [300] seconds, key:victimforged@10.0.0.2FORGED"));
        } finally {
            captured.detach();
        }
    }

    /** The buckets themselves are untouched by the log-safe form: the key keeps its full, raw input. */
    @Test
    public void logSafeOnlyChangesWhatIsLoggedNotTheBuckets() {
        guard.failLockThreshold = 1;
        guard.recordFailure("a\r\nb", "10.0.0.1");

        // folded like the account lookup: a line break inside the name makes it another bucket,
        // so the raw spelling stays locked while its log-safe spelling is a different bucket
        guard.checkAllowed("ab", "10.0.0.1");
        try {
            guard.checkAllowed("a\r\nb", "10.0.0.1");
            Assert.fail("expected the raw spelling to be locked");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
    }

    // ------------------------------------------------------------------
    // the address dimension of the key
    // ------------------------------------------------------------------

    private static HttpServletRequest request(final String remoteAddr, final String... clientIpHeaders) {
        final List<String> values = Arrays.asList(clientIpHeaders);
        return (HttpServletRequest) Proxy.newProxyInstance(LoginGuardTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, m, a) -> {
                    switch (m.getName()) {
                        case "getRemoteAddr":
                            return remoteAddr;
                        case "getHeaders":
                            return values.isEmpty() ? Collections.emptyEnumeration() : Collections.enumeration(values);
                        default:
                            throw new AssertionError("the address judge reads nothing else, was asked for " + m.getName());
                    }
                });
    }

    /**
     * The key's address is the peer's — unless the peer is a trusted proxy, in which case it is the
     * client address the proxy passed in {@code X-DATAPOLY-Client-IP}. Behind the gateway the peer
     * address alone made every client of a username share one lockout bucket.
     */
    @Test
    public void clientAddressIsTheClientsOnceThePeerIsATrustedProxy() {
        Assert.assertEquals("10.9.9.9", guard.clientAddress(request("10.9.9.9", "203.0.113.5")));

        guard.trustedProxyCidrs = "10.9.9.9";
        Assert.assertEquals("203.0.113.5", guard.clientAddress(request("10.9.9.9", "203.0.113.5")));
        Assert.assertEquals("a dual-stack peer is still that proxy",
                "203.0.113.5", guard.clientAddress(request("::ffff:10.9.9.9", "203.0.113.5")));
        guard.trustedProxyCidrs = "127.0.0.1";
        Assert.assertEquals("a loopback rule covers both loopback spellings",
                "203.0.113.5", guard.clientAddress(request("0:0:0:0:0:0:0:1", "203.0.113.5")));
        Assert.assertEquals("203.0.113.5", guard.clientAddress(request("::ffff:127.0.0.1", "203.0.113.5")));
        guard.trustedProxyCidrs = "10.9.9.9";

        Assert.assertEquals("anybody else's header is a bare claim",
                "198.51.100.1", guard.clientAddress(request("198.51.100.1", "203.0.113.5")));
        Assert.assertEquals("no address, no header to trust", null, guard.clientAddress(request(null, "203.0.113.5")));
    }

    @Test
    public void aClientAddressThatIsNoIpLiteralLeavesTheKeyOnThePeer() {
        guard.trustedProxyCidrs = "10.9.9.9";
        for (String value : new String[]{"unknown", "client.example", "203.0.113.5:8080", "", "203.0.113.5, 203.0.113.6"}) {
            Assert.assertEquals("not an address: [" + value + "]", "10.9.9.9",
                    guard.clientAddress(request("10.9.9.9", value)));
        }
        Assert.assertEquals("several values name no single client", "10.9.9.9",
                guard.clientAddress(request("10.9.9.9", "203.0.113.5", "203.0.113.6")));
        Assert.assertEquals("no header at all", "10.9.9.9", guard.clientAddress(request("10.9.9.9")));
    }

    /** The shipped default is an empty list: then the header is not so much as read. */
    @Test
    public void withoutTrustedProxiesTheHeaderIsNeverRead() {
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(LoginGuardTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, m, a) -> {
                    if ("getRemoteAddr".equals(m.getName())) {
                        return "10.9.9.9";
                    }
                    throw new AssertionError("no trusted proxy configured: the header must not be read ("
                            + m.getName() + ")");
                });

        Assert.assertEquals("10.9.9.9", guard.clientAddress(request));
        guard.trustedProxyCidrs = "  ";
        Assert.assertEquals("10.9.9.9", guard.clientAddress(request));
    }

    /** What the callers do: the resolved address is what all three guarded calls are keyed on. */
    @Test
    public void theLockoutFollowsTheResolvedAddress() {
        guard.trustedProxyCidrs = "10.9.9.9";
        guard.failLockThreshold = 1;

        guard.recordFailure("admin", guard.clientAddress(request("10.9.9.9", "203.0.113.5")));

        try {
            guard.checkAllowed("admin", guard.clientAddress(request("10.9.9.9", "203.0.113.5")));
            Assert.fail("that client's bucket must be locked");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_TOO_MANY_REQUESTS, e.getCode());
        }
        guard.checkAllowed("admin", guard.clientAddress(request("10.9.9.9", "203.0.113.6")));
        guard.checkAllowed("admin", guard.clientAddress(request("198.51.100.1", "203.0.113.5")));
    }

    private Map<String, LoginGuard.RateWindow> rateWindows() {
        return fieldValue(guard, "rateWindows");
    }

    private Map<String, LoginGuard.FailState> failStates() {
        return fieldValue(guard, "failStates");
    }
}
