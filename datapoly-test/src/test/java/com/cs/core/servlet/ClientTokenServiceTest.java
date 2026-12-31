// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.cache.CacheFactory;
import com.cs.cache.DistributedCache;
import com.cs.common.dto.AccessToken;
import com.cs.common.enums.AliveTimeEnum;
import com.cs.common.enums.DurationTimeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.util.TokenUtils;
import com.cs.core.exec.ExecutorMetadataCache;
import com.cs.persistence.dao.AppClientDao;
import com.cs.persistence.entity.AppClientEntity;
import org.junit.*;

import static com.cs.testing.ReflectionTestSupport.setField;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.lang.reflect.Field;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One-shot token consumption, rotation revocation and null-safe handling (S4):
 * the DB fallback path must consume one-time tokens on verification, and rotating a token must evict the old one.
 * Also covers startup rehydration, expiry checks on generate, token-alive semantics and the
 * after-commit cache synchronization.
 */
public class ClientTokenServiceTest {

    private ClientTokenService service;
    private FakeAppClientDao appClientDao;
    private Map<String, AccessToken> cacheMap;

    @Before
    public void setUp() throws Exception {
        service = new ClientTokenService();
        appClientDao = new FakeAppClientDao();
        cacheMap = new ConcurrentHashMap<>();
        CacheFactory cacheFactory = new CacheFactory() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Map<String, T> getCacheMap(String key, Class<T> clazz) {
                return (Map<String, T>) cacheMap;
            }

            @Override
            public DistributedCache getDistributedCache(String name) {
                return null;
            }
        };
        inject("appClientDao", appClientDao);
        inject("cacheFactory", cacheFactory);
    }

    /* ------------------------------ verification ------------------------------ */

    @Test
    public void oneTimeTokenFromDbFallbackIsConsumed() {
        String token = buildToken("once");
        AppClientEntity entity = entity("app-once", DurationTimeEnum.ONLY_ONCE);
        entity.setAccessToken(token);
        appClientDao.byAppKey.put("app-once", entity);
        appClientDao.byAccessToken.put(token, entity);

        Assert.assertEquals("app-once", service.verifyTokenAndGetAppKey(token));
        Assert.assertEquals(Collections.singletonList("app-once"), appClientDao.clearedAppKeys);
        Assert.assertFalse("one-shot token must not be cached", cacheMap.containsKey(token));

        // Second replay: the DB row is consumed, nothing in cache — rejected
        Assert.assertNull(service.verifyTokenAndGetAppKey(token));
    }

    @Test
    public void reusableTokenFromDbFallbackIsCachedNotConsumed() {
        String token = buildToken("reuse");
        AppClientEntity entity = entity("app-reuse", DurationTimeEnum.FOR_EVER);
        entity.setAccessToken(token);
        appClientDao.byAppKey.put("app-reuse", entity);
        appClientDao.byAccessToken.put(token, entity);

        Assert.assertEquals("app-reuse", service.verifyTokenAndGetAppKey(token));
        Assert.assertTrue("reusable token should be cached for later calls", cacheMap.containsKey(token));
        Assert.assertTrue(appClientDao.clearedAppKeys.isEmpty());
        // Second call is served (from the cache path)
        Assert.assertEquals("app-reuse", service.verifyTokenAndGetAppKey(token));
    }

    @Test
    public void blankTokenIsRejectedWithoutLookup() {
        Assert.assertNull(service.verifyTokenAndGetAppKey(null));
        Assert.assertNull(service.verifyTokenAndGetAppKey(""));
        Assert.assertNull(service.verifyTokenAndGetAppKey("   "));
        Assert.assertTrue(appClientDao.byAccessTokenLookups.isEmpty());
    }

    @Test
    public void unknownShortTokenIsRejectedWithoutDbFallback() {
        // only tokens of the exact generated length fall back to the database
        Assert.assertNull(service.verifyTokenAndGetAppKey("short-token"));
        Assert.assertTrue(appClientDao.byAccessTokenLookups.isEmpty());
    }

    @Test
    public void dbFallbackWithUnknownTokenReturnsNull() {
        String token = buildToken("unknown");
        Assert.assertNull(service.verifyTokenAndGetAppKey(token));
        Assert.assertEquals(Collections.singletonList(token), appClientDao.byAccessTokenLookups);
    }

    @Test
    public void dbFallbackWithExpiredTokenIsClearedAndRejected() {
        String token = buildToken("expired");
        AppClientEntity entity = entity("app-exp", DurationTimeEnum.TIME_VALUE);
        entity.setAccessToken(token);
        entity.setExpireAt(System.currentTimeMillis() / 1000L - 60);
        appClientDao.byAppKey.put("app-exp", entity);
        appClientDao.byAccessToken.put(token, entity);

        Assert.assertNull(service.verifyTokenAndGetAppKey(token));
        Assert.assertEquals(Collections.singletonList("app-exp"), appClientDao.clearedAppKeys);
        Assert.assertFalse(cacheMap.containsKey(token));
    }

    @Test
    public void cachedTokenWithNullExpireSecondsIsRejected() {
        cacheMap.put("cached", AccessToken.builder()
                .appKey("app-a").accessToken("cached")
                .createTimestamp(System.currentTimeMillis() / 1000L)
                .expireSeconds(null)
                .build());
        Assert.assertNull(service.verifyTokenAndGetAppKey("cached"));
    }

    /**
     * Two requests carrying the same one-shot token read the row before either consumed it; only the
     * one whose conditional consume clears the row gets through, the other is refused like a replay —
     * on the DB fallback path and on the cached one alike.
     */
    @Test
    public void oneTimeTokenLostToAConcurrentRequestIsRefused() {
        String token = buildToken("once-raced");
        AppClientEntity entity = entity("app-once-raced", DurationTimeEnum.ONLY_ONCE);
        entity.setAccessToken(token);
        appClientDao.byAppKey.put("app-once-raced", entity);
        appClientDao.byAccessToken.put(token, entity);
        appClientDao.loseConsumeRace = true;
        try {
            Assert.assertNull(service.verifyTokenAndGetAppKey(token));
            Assert.assertTrue("nothing was cleared by the loser", appClientDao.clearedAppKeys.isEmpty());

            String cached = "oneshot-cached-raced";
            AppClientEntity cachedEntity = entity("app-c1-raced", DurationTimeEnum.ONLY_ONCE);
            cachedEntity.setAccessToken(cached);
            appClientDao.byAppKey.put("app-c1-raced", cachedEntity);
            cacheMap.put(cached, AccessToken.builder()
                    .appKey("app-c1-raced").accessToken(cached)
                    .createTimestamp(System.currentTimeMillis() / 1000L)
                    .expireSeconds(0L)
                    .build());
            Assert.assertNull(service.verifyTokenAndGetAppKey(cached));
            Assert.assertFalse("the cache entry is gone either way", cacheMap.containsKey(cached));
        } finally {
            appClientDao.loseConsumeRace = false;
        }
    }

    @Test
    public void cachedOneShotTokenIsConsumedOnUse() {
        String token = "oneshot-cached";
        AppClientEntity entity = entity("app-c1", DurationTimeEnum.ONLY_ONCE);
        entity.setAccessToken(token);
        appClientDao.byAppKey.put("app-c1", entity);
        cacheMap.put(token, AccessToken.builder()
                .appKey("app-c1").accessToken(token)
                .createTimestamp(System.currentTimeMillis() / 1000L)
                .expireSeconds(0L)
                .build());

        Assert.assertEquals("app-c1", service.verifyTokenAndGetAppKey(token));
        Assert.assertFalse("consumed one-shot entry must leave the cache", cacheMap.containsKey(token));
        Assert.assertEquals(Collections.singletonList("app-c1"), appClientDao.clearedAppKeys);

        // replay: cache empty, DB row cleared
        Assert.assertNull(service.verifyTokenAndGetAppKey(token));
    }

    @Test
    public void cachedLongevityTokenNeverExpires() {
        cacheMap.put("long", AccessToken.builder()
                .appKey("app-long").accessToken("long")
                .createTimestamp(1L)
                .expireSeconds(-1L)
                .build());
        Assert.assertEquals("app-long", service.verifyTokenAndGetAppKey("long"));
        Assert.assertTrue("long-lived token must stay cached", cacheMap.containsKey("long"));
    }

    @Test
    public void cachedTokenPastItsLifetimeIsRejected() {
        long now = System.currentTimeMillis() / 1000L;
        cacheMap.put("stale", AccessToken.builder()
                .appKey("app-stale").accessToken("stale")
                .createTimestamp(now - 100L)
                .expireSeconds(10L)
                .build());
        Assert.assertNull(service.verifyTokenAndGetAppKey("stale"));
    }

    @Test
    public void cachedTokenWithinLifetimeIsAccepted() {
        long now = System.currentTimeMillis() / 1000L;
        cacheMap.put("fresh", AccessToken.builder()
                .appKey("app-fresh").accessToken("fresh")
                .createTimestamp(now)
                .expireSeconds(600L)
                .build());
        Assert.assertEquals("app-fresh", service.verifyTokenAndGetAppKey("fresh"));
    }

    /* -------------------------------- generation -------------------------------- */

    @Test
    public void rotationRevokesOldTokenFromCache() {
        String oldToken = buildToken("old");
        AppClientEntity entity = entity("app-rot", DurationTimeEnum.FOR_EVER);
        entity.setAccessToken(oldToken);
        appClientDao.byAppKey.put("app-rot", entity);
        AccessToken oldCached = AccessToken.builder()
                .appKey("app-rot").accessToken(oldToken)
                .createTimestamp(System.currentTimeMillis() / 1000L)
                .expireSeconds(60L)
                .build();
        cacheMap.put(oldToken, oldCached);

        AccessToken fresh = service.generateToken("app-rot", "sec-app-rot");
        Assert.assertNotEquals(oldToken, fresh.getAccessToken());
        Assert.assertEquals(1, appClientDao.updatedTokens.size());
        Assert.assertFalse("old token must be evicted on rotation", cacheMap.containsKey(oldToken));
        Assert.assertTrue("new token must be cached", cacheMap.containsKey(fresh.getAccessToken()));
    }

    @Test
    public void nullTokenAliveDoesNotThrow() {
        AppClientEntity entity = entity("app-nullalive", DurationTimeEnum.FOR_EVER);
        entity.setTokenAlive(null);
        appClientDao.byAppKey.put("app-nullalive", entity);

        AccessToken token = service.generateToken("app-nullalive", "sec-app-nullalive");
        Assert.assertNotNull(token);
    }

    @Test
    public void timeValueClientWithNullExpireAtIsRejected() {
        AppClientEntity entity = entity("app-noexpire", DurationTimeEnum.TIME_VALUE);
        entity.setExpireAt(null);
        appClientDao.byAppKey.put("app-noexpire", entity);

        try {
            service.generateToken("app-noexpire", "sec-app-noexpire");
            Assert.fail("expected expired client rejection");
        } catch (CommonException e) {
            // fail-closed on a missing expireAt: refused like an expired client, and by that rule only
            Assert.assertEquals(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, e.getCode());
            Assert.assertTrue(String.valueOf(e.getMessage()), e.getMessage().contains("client.id.expired"));
        }
        Assert.assertTrue("no token may be issued", appClientDao.updatedTokens.isEmpty());
        Assert.assertTrue("no token may be cached", cacheMap.isEmpty());
    }

    @Test
    public void unknownClientIdIsRejected() {
        try {
            service.generateToken("no-such-client", "whatever");
            Assert.fail("expected invalid client rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, e.getCode());
            Assert.assertTrue(String.valueOf(e.getMessage()), e.getMessage().contains("client.id.invalid"));
        }
    }

    @Test
    public void clientConfiguredForAnotherAlgorithmCannotExchangeForAToken() {
        AppClientEntity entity = entity("app-hmac", DurationTimeEnum.FOR_EVER);
        entity.setAuthType("hmac-sha256");
        appClientDao.byAppKey.put("app-hmac", entity);

        try {
            service.generateToken("app-hmac", "sec-app-hmac");
            Assert.fail("a non-token client must not obtain a bearer token");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, e.getCode());
        }
        Assert.assertTrue("no token may be issued or cached", cacheMap.isEmpty());
    }

    @Test
    public void wrongSecretIsRejected() {
        appClientDao.byAppKey.put("app-sec", entity("app-sec", DurationTimeEnum.FOR_EVER));
        try {
            service.generateToken("app-sec", "wrong-secret");
            Assert.fail("expected invalid secret rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, e.getCode());
            Assert.assertTrue(String.valueOf(e.getMessage()), e.getMessage().contains("client.secret.invalid"));
        }
    }

    @Test
    public void timeValueClientAlreadyExpiredIsRejected() {
        AppClientEntity entity = entity("app-past", DurationTimeEnum.TIME_VALUE);
        entity.setExpireAt(System.currentTimeMillis() / 1000L - 5);
        appClientDao.byAppKey.put("app-past", entity);
        try {
            service.generateToken("app-past", "sec-app-past");
            Assert.fail("expected expired client rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, e.getCode());
        }
    }

    @Test
    public void onlyOnceClientAlreadyUsedIsRejected() {
        AppClientEntity entity = entity("app-used", DurationTimeEnum.ONLY_ONCE);
        Timestamp earlier = new Timestamp(System.currentTimeMillis() - 60_000L);
        entity.setCreateTime(earlier);
        appClientDao.byAppKey.put("app-used", entity);
        try {
            service.generateToken("app-used", "sec-app-used");
            Assert.fail("expected one-shot already-used rejection");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, e.getCode());
        }
    }

    @Test
    public void onlyOnceClientWithOutstandingTokenIsRejectedWhileTimestampsStillMatch() {
        // create_time == update_time is what PostgreSQL reports forever (its schema never refreshes
        // update_time), and what MySQL reports for a second call within the same second
        AppClientEntity entity = entity("app-outstanding", DurationTimeEnum.ONLY_ONCE);
        entity.setAccessToken(buildToken("issued"));
        appClientDao.byAppKey.put("app-outstanding", entity);
        try {
            service.generateToken("app-outstanding", "sec-app-outstanding");
            Assert.fail("expected one-shot rejection while the first token is still outstanding");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_CLIENT_FORBIDDEN, e.getCode());
        }
    }

    @Test
    public void longevityClientReusesPersistedTokenWithoutRotation() {
        String existing = buildToken("kept");
        AppClientEntity entity = entity("app-keep", DurationTimeEnum.FOR_EVER);
        entity.setTokenAlive(AliveTimeEnum.LONGEVITY);
        entity.setAccessToken(existing);
        Timestamp updated = new Timestamp(System.currentTimeMillis() - 5000L);
        entity.setUpdateTime(updated);
        appClientDao.byAppKey.put("app-keep", entity);

        AccessToken token = service.generateToken("app-keep", "sec-app-keep");
        Assert.assertEquals("longevity clients keep their persisted token", existing, token.getAccessToken());
        Assert.assertTrue("no DB update when the token does not rotate", appClientDao.updatedTokens.isEmpty());
        Assert.assertEquals((Long) (updated.getTime() / 1000L), token.getCreateTimestamp());
        Assert.assertEquals((Long) (-1L), token.getExpireSeconds());
        Assert.assertTrue("longevity token stays in the cache", cacheMap.containsKey(existing));
    }

    @Test
    public void zeroExpireSecondsFallsBackToDefaultDuration() {
        AppClientEntity entity = entity("app-zero", DurationTimeEnum.FOR_EVER);
        entity.setTokenAlive(null);
        entity.setExpireAt(System.currentTimeMillis() / 1000L + 5);
        appClientDao.byAppKey.put("app-zero", entity);

        AccessToken token = service.generateToken("app-zero", "sec-app-zero");
        Assert.assertEquals((Long) Long.valueOf(7200L), token.getExpireSeconds());
    }

    @Test
    public void newTokenIsPersistedAndCachedAfterCall() {
        AppClientEntity entity = entity("app-new", DurationTimeEnum.FOR_EVER);
        appClientDao.byAppKey.put("app-new", entity);

        AccessToken token = service.generateToken("app-new", "sec-app-new");
        Assert.assertEquals(1, appClientDao.updatedTokens.size());
        Assert.assertEquals(token.getAccessToken(), appClientDao.updatedTokens.get(0));
        Assert.assertSame(token, cacheMap.get(token.getAccessToken()));
        Assert.assertEquals((Long) Long.valueOf(7200L), token.getExpireSeconds());
    }

    @Test
    public void cacheWriteRunsOnlyAfterTransactionCommit() throws Exception {
        AppClientEntity entity = entity("app-tx", DurationTimeEnum.FOR_EVER);
        appClientDao.byAppKey.put("app-tx", entity);

        TransactionSynchronizationManager.initSynchronization();
        AccessToken token;
        try {
            token = service.generateToken("app-tx", "sec-app-tx");
            Assert.assertFalse("inside the transaction the cache must not be written yet",
                    cacheMap.containsKey(token.getAccessToken()));

            List<TransactionSynchronization> synchronizations =
                    TransactionSynchronizationManager.getSynchronizations();
            Assert.assertEquals(1, synchronizations.size());
            synchronizations.get(0).afterCommit();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        Assert.assertTrue("after commit the token must be cached", cacheMap.containsKey(token.getAccessToken()));
    }

    @Test
    public void oneTimeClientWithPastExpireAtGeneratesTokenNotCached() {
        AppClientEntity entity = entity("app-ot0", DurationTimeEnum.ONLY_ONCE);
        entity.setExpireAt(System.currentTimeMillis() / 1000L - 5);
        appClientDao.byAppKey.put("app-ot0", entity);

        AccessToken token = service.generateToken("app-ot0", "sec-app-ot0");
        Assert.assertNotNull(token);
        Assert.assertEquals(1, appClientDao.updatedTokens.size());
        // expireSeconds resolves to 0 and the after-commit hook removes instead of caching
        Assert.assertEquals((Long) Long.valueOf(0L), token.getExpireSeconds());
        Assert.assertFalse("zero-expiry one-shot token must not be cached",
                cacheMap.containsKey(token.getAccessToken()));
    }

    @Test
    public void longevityClientWithExpireAtIsCappedFromCreation() {
        AppClientEntity entity = entity("app-cap", DurationTimeEnum.FOR_EVER);
        entity.setTokenAlive(AliveTimeEnum.LONGEVITY);
        entity.setAccessToken(buildToken("cap"));
        long now = System.currentTimeMillis();
        entity.setUpdateTime(new Timestamp(now - 5000L));
        entity.setExpireAt(now / 1000L + 1000);
        appClientDao.byAppKey.put("app-cap", entity);

        AccessToken token = service.generateToken("app-cap", "sec-app-cap");
        // LONGEVITY + expireAt: lifetime computed from creation, not from "now"
        long expected = (now / 1000L + 1000) - ((now - 5000L) / 1000L);
        Assert.assertEquals((Long) expected, token.getExpireSeconds());
    }

    @Test
    public void periodClientWithExpireAtIsCappedToSecondsLeft() {
        AppClientEntity entity = entity("app-left", DurationTimeEnum.FOR_EVER);
        long fixtureAt = System.currentTimeMillis() / 1000L;
        long expireAt = fixtureAt + 10;
        entity.setExpireAt(expireAt);
        appClientDao.byAppKey.put("app-left", entity);

        AccessToken token = service.generateToken("app-left", "sec-app-left");
        long after = System.currentTimeMillis() / 1000L;
        // seconds left = expireAt - now, taken somewhere between the two clock readings: an exact 10
        // expected one particular second and failed whenever the clock ticked in between
        long expireSeconds = token.getExpireSeconds();
        Assert.assertTrue("seconds left until expireAt, expected " + (expireAt - after) + "..10 but was "
                + expireSeconds, expireSeconds >= expireAt - after && expireSeconds <= expireAt - fixtureAt);
    }

    @Test
    public void zeroExpireAtMeansNoExpiryAndFallsBackToDefault() {
        AppClientEntity entity = entity("app-e0", DurationTimeEnum.FOR_EVER);
        entity.setExpireAt(0L);
        appClientDao.byAppKey.put("app-e0", entity);

        AccessToken token = service.generateToken("app-e0", "sec-app-e0");
        Assert.assertEquals((Long) Long.valueOf(7200L), token.getExpireSeconds());
    }

    @Test
    public void longevityClientWithoutTokenGetsFreshOne() {
        AppClientEntity entity = entity("app-fresh", DurationTimeEnum.FOR_EVER);
        entity.setTokenAlive(AliveTimeEnum.LONGEVITY);
        appClientDao.byAppKey.put("app-fresh", entity);

        AccessToken token = service.generateToken("app-fresh", "sec-app-fresh");
        Assert.assertNotNull(token.getAccessToken());
        Assert.assertEquals(1, appClientDao.updatedTokens.size());
        Assert.assertEquals((Long) (-1L), token.getExpireSeconds());
        Assert.assertTrue(cacheMap.containsKey(token.getAccessToken()));
    }

    @Test
    public void dbFallbackWithFutureExpireAtIsAcceptedAndCached() {
        String token = buildToken("future");
        AppClientEntity entity = entity("app-fut", DurationTimeEnum.TIME_VALUE);
        entity.setAccessToken(token);
        entity.setExpireAt(System.currentTimeMillis() / 1000L + 3600);
        appClientDao.byAppKey.put("app-fut", entity);
        appClientDao.byAccessToken.put(token, entity);

        Assert.assertEquals("app-fut", service.verifyTokenAndGetAppKey(token));
        Assert.assertTrue(cacheMap.containsKey(token));
        Assert.assertTrue(appClientDao.clearedAppKeys.isEmpty());
    }

    @Test
    public void verifyAuthGroupBypassesCacheWhenDisabled() throws Exception {
        ExecutorMetadataCache metadataCache = new ExecutorMetadataCache();
        Field enabled = ExecutorMetadataCache.class.getDeclaredField("authGroupEnabled");
        enabled.setAccessible(true);
        enabled.setBoolean(metadataCache, false);
        inject("executorMetadataCache", metadataCache);
        appClientDao.authGroups.put("app-direct", Boolean.TRUE);

        Assert.assertTrue(service.verifyAuthGroup("app-direct", 3L));
        // with the cache disabled the loader runs on every call
        appClientDao.authGroups.put("app-direct", Boolean.FALSE);
        Assert.assertFalse(service.verifyAuthGroup("app-direct", 3L));
        Assert.assertEquals(2, appClientDao.authGroupCalls.size());
    }

    @Test
    public void cachedTokenWithNullCreateTimestampIsTreatedAsFresh() {
        cacheMap.put("notime", AccessToken.builder()
                .appKey("app-nt").accessToken("notime")
                .createTimestamp(null)
                .expireSeconds(600L)
                .build());
        Assert.assertEquals("app-nt", service.verifyTokenAndGetAppKey("notime"));
    }

    @Test
    public void dbFallbackWithNullUpdateTimeUsesCurrentTime() {
        String token = buildToken("notime-db");
        AppClientEntity entity = entity("app-ntdb", DurationTimeEnum.FOR_EVER);
        entity.setAccessToken(token);
        entity.setUpdateTime(null);
        appClientDao.byAppKey.put("app-ntdb", entity);
        appClientDao.byAccessToken.put(token, entity);

        long before = System.currentTimeMillis() / 1000L;
        Assert.assertEquals("app-ntdb", service.verifyTokenAndGetAppKey(token));
        AccessToken cached = cacheMap.get(token);
        Assert.assertNotNull(cached);
        Assert.assertTrue("null updateTime falls back to the current timestamp",
                cached.getCreateTimestamp() >= before);
    }

    @Test
    public void timeValueClientWithFutureExpireAtSucceeds() {
        AppClientEntity entity = entity("app-future", DurationTimeEnum.TIME_VALUE);
        entity.setExpireAt(System.currentTimeMillis() / 1000L + 3600);
        appClientDao.byAppKey.put("app-future", entity);

        AccessToken token = service.generateToken("app-future", "sec-app-future");
        Assert.assertNotNull(token);
        // seconds-left (~3600) is what applies, capped by the PERIOD token-alive value
        long expireSeconds = token.getExpireSeconds();
        Assert.assertTrue("expected ~3600 seconds left, got " + expireSeconds,
                expireSeconds > 3500L && expireSeconds <= 3600L);
    }

    @Test
    public void negativeExpireAtMeansNoAbsoluteExpiry() {
        AppClientEntity entity = entity("app-neg", DurationTimeEnum.FOR_EVER);
        entity.setExpireAt(-1L);
        appClientDao.byAppKey.put("app-neg", entity);

        AccessToken token = service.generateToken("app-neg", "sec-app-neg");
        // negative expireAt is the "no absolute expiry" sentinel: token-alive value applies
        Assert.assertEquals((Long) Long.valueOf(7200L), token.getExpireSeconds());
    }

    /* ------------------------- startup rehydration (init) ------------------------- */

    /**
     * Startup rehydration: a row's token is restored into the cache only while it can still be served —
     * a reusable token with no expiry; a time-value token that has nothing to expire on, that expired,
     * or a one-time token is left out, and the ones that died on their expiry are cleared in the row.
     * Whatever happens to the token, the secret is masked for display.
     */
    @Test
    public void initRehydratesOnlyTheTokensThatCanStillBeServed() throws Exception {
        Object[][] rows = {
                // case, duration, what to set on the row, has a token, restored, cleared in the row
                {"a reusable token", DurationTimeEnum.FOR_EVER, (java.util.function.Consumer<AppClientEntity>) e -> {}, true, true, false},
                {"a row without a token", DurationTimeEnum.FOR_EVER, (java.util.function.Consumer<AppClientEntity>) e -> {}, false, false, false},
                {"a time-value token with no expireAt", DurationTimeEnum.TIME_VALUE, (java.util.function.Consumer<AppClientEntity>) e -> e.setExpireAt(null), true, false, true},
                {"a time-value token with expireAt 0", DurationTimeEnum.TIME_VALUE, (java.util.function.Consumer<AppClientEntity>) e -> e.setExpireAt(0L), true, false, true},
                {"a time-value token that expired", DurationTimeEnum.TIME_VALUE,
                        (java.util.function.Consumer<AppClientEntity>) e -> e.setExpireAt(System.currentTimeMillis() / 1000L - 10), true, false, true},
                {"a one-time token", DurationTimeEnum.ONLY_ONCE, (java.util.function.Consumer<AppClientEntity>) e -> {}, true, false, false},
        };
        for (int i = 0; i < rows.length; i++) {
            // every row is rehydrated on its own: the cache and the DAO start from scratch
            service = new ClientTokenService();
            appClientDao = new FakeAppClientDao();
            cacheMap = new ConcurrentHashMap<>();
            CacheFactory cacheFactory = new CacheFactory() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> Map<String, T> getCacheMap(String key, Class<T> clazz) {
                    return (Map<String, T>) cacheMap;
                }

                @Override
                public DistributedCache getDistributedCache(String name) {
                    return null;
                }
            };
            inject("appClientDao", appClientDao);
            inject("cacheFactory", cacheFactory);

            String appKey = "app-" + i;
            String token = buildToken("init" + i);
            AppClientEntity entity = entity(appKey, (DurationTimeEnum) rows[i][1]);
            ((java.util.function.Consumer<AppClientEntity>) rows[i][2]).accept(entity);
            if ((Boolean) rows[i][3]) {
                entity.setAccessToken(token);
                appClientDao.byAccessToken.put(token, entity);
            }
            appClientDao.allRows.add(entity);

            service.init();

            String what = (String) rows[i][0];
            Assert.assertEquals(what + ": restored into the cache", (Boolean) rows[i][4], cacheMap.containsKey(token));
            Assert.assertEquals(what + ": cleared in the row", (Boolean) rows[i][5],
                    appClientDao.clearedAppKeys.contains(appKey));
            Assert.assertEquals(what + ": secret masked for display", "******", entity.getAppSecret());
            if ((Boolean) rows[i][4]) {
                Assert.assertEquals(what, appKey, cacheMap.get(token).getAppKey());
            }
        }
    }

    @Test
    public void initRethrowsDaoFailure() {
        appClientDao.listAllFailure = new IllegalStateException("db down");
        try {
            service.init();
            Assert.fail("expected dao failure to propagate");
        } catch (IllegalStateException expected) {
            // init must surface load failures (startup fails loudly)
        }
    }

    /* ------------------------------ auth-group cache ------------------------------ */

    @Test
    public void verifyAuthGroupDelegatesAndCachesPerClientAndGroup() throws Exception {
        ExecutorMetadataCache metadataCache = new ExecutorMetadataCache();
        // plain unit test: @Value defaults are 0 — pin real TTL/size so entries actually cache
        Field ttl = ExecutorMetadataCache.class.getDeclaredField("ttlSeconds");
        ttl.setAccessible(true);
        ttl.setLong(metadataCache, 60L);
        Field maxSize = ExecutorMetadataCache.class.getDeclaredField("maximumSize");
        maxSize.setAccessible(true);
        maxSize.setInt(metadataCache, 100);
        metadataCache.init();
        inject("executorMetadataCache", metadataCache);
        appClientDao.authGroups.put("app-grp", Boolean.TRUE);

        Assert.assertTrue(service.verifyAuthGroup("app-grp", 7L));

        // grant revoked in the DB: within the short TTL the cached value is still served
        appClientDao.authGroups.put("app-grp", Boolean.FALSE);
        Assert.assertTrue("cached grant must be reused within the TTL",
                service.verifyAuthGroup("app-grp", 7L));

        // a different group for the same client is a different cache entry
        Assert.assertFalse(service.verifyAuthGroup("app-grp", 8L));
        Assert.assertEquals(Arrays.asList("app-grp:7", "app-grp:8"), appClientDao.authGroupCalls);
    }

    private AppClientEntity entity(String appKey, DurationTimeEnum duration) {
        AppClientEntity entity = new AppClientEntity();
        entity.setAppKey(appKey);
        entity.setName("name-" + appKey);
        entity.setAppSecret("sec-" + appKey);
        entity.setExpireDuration(duration);
        entity.setTokenAlive(AliveTimeEnum.PERIOD);
        Timestamp now = new Timestamp(System.currentTimeMillis());
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        return entity;
    }

    private String buildToken(String prefix) {
        int len = TokenUtils.getTokenStringLength();
        StringBuilder sb = new StringBuilder(prefix);
        while (sb.length() < len) {
            sb.append('x');
        }
        return sb.toString();
    }

    private void inject(String name, Object value) {
        setField(service, name, value);
    }

    private static class FakeAppClientDao extends AppClientDao {

        private final Map<String, AppClientEntity> byAccessToken = new HashMap<>();
        private final Map<String, AppClientEntity> byAppKey = new HashMap<>();
        private final List<String> clearedAppKeys = new ArrayList<>();
        /** Makes consumeToken answer 0: a concurrent request carrying the same token got there first. */
        boolean loseConsumeRace;
        private final List<String> updatedTokens = new ArrayList<>();
        private final List<AppClientEntity> allRows = new ArrayList<>();
        private final List<String> byAccessTokenLookups = new ArrayList<>();
        private final Map<String, Boolean> authGroups = new HashMap<>();
        private final List<String> authGroupCalls = new ArrayList<>();
        private RuntimeException listAllFailure;

        @Override
        public AppClientEntity getByAccessToken(String accessToken) {
            byAccessTokenLookups.add(accessToken);
            return byAccessToken.get(accessToken);
        }

        @Override
        public AppClientEntity getByAppKey(String appKey) {
            return byAppKey.get(appKey);
        }

        @Override
        public void clearTokenByAppKey(String appKey) {
            clearedAppKeys.add(appKey);
            byAccessToken.clear();
            AppClientEntity entity = byAppKey.get(appKey);
            if (null != entity) {
                entity.setAccessToken(null);
            }
        }

        /** What the conditional statement answers: 1 only while the row still carries that token. */
        @Override
        public int consumeToken(String appKey, String token) {
            AppClientEntity entity = byAppKey.get(appKey);
            if (loseConsumeRace || null == entity || null == token || !token.equals(entity.getAccessToken())) {
                return 0;
            }
            clearedAppKeys.add(appKey);
            byAccessToken.clear();
            entity.setAccessToken(null);
            return 1;
        }

        @Override
        public void updateTokenByAppKey(String appKey, String token) {
            updatedTokens.add(token);
            AppClientEntity entity = byAppKey.get(appKey);
            if (null != entity) {
                entity.setAccessToken(token);
            }
        }

        @Override
        public List<AppClientEntity> listAll() {
            if (null != listAllFailure) {
                throw listAllFailure;
            }
            return allRows;
        }

        @Override
        public boolean existsAuthGroups(String appKey, Long groupId) {
            authGroupCalls.add(appKey + ":" + groupId);
            return Boolean.TRUE.equals(authGroups.get(appKey));
        }
    }
}
