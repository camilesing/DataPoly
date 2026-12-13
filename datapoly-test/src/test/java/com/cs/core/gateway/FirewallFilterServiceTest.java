// Copyright tang.  All rights reserved.
// Use of this source code is governed by a BSD-style license
package com.cs.core.gateway;

import com.cs.common.enums.*;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.dto.UpdateFirewallRulesRequest;
import com.cs.persistence.dao.FirewallRulesDao;
import com.cs.persistence.entity.FirewallRulesEntity;
import com.cs.persistence.mapper.FirewallRulesMapper;
import org.apache.ibatis.type.EnumTypeHandler;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/**
 * Firewall rule snapshot evaluation and unloaded backoff (A6): white/blacklists, address parsing, OFF passthrough,
 * fail-closed throwing when not loaded, and backoff-window semantics.
 */
public class FirewallFilterServiceTest {

    @Test
    public void whiteListAllowsListedOnlyAndParsesAddresses() {
        FirewallFilterService service = new FirewallFilterService();
        service.loaded = new FirewallFilterService.LoadedFirewallRules(
                rules(OnOffEnum.ON, WhiteBlackEnum.WHITE, "1.2.3.4\n 5.6.7.8 \n\n"));
        assertTrue(service.isLoaded());
        assertTrue(service.canAccess("1.2.3.4"));
        assertTrue(service.canAccess("5.6.7.8"));
        assertFalse(service.canAccess("9.9.9.9"));
    }

    @Test
    public void blackListDeniesListedOnly() {
        FirewallFilterService service = new FirewallFilterService();
        service.loaded = new FirewallFilterService.LoadedFirewallRules(
                rules(OnOffEnum.ON, WhiteBlackEnum.BLACK, "1.2.3.4"));
        assertFalse(service.canAccess("1.2.3.4"));
        assertTrue(service.canAccess("5.6.7.8"));
    }

    @Test
    public void offAllowsEverything() {
        FirewallFilterService service = new FirewallFilterService();
        service.loaded = new FirewallFilterService.LoadedFirewallRules(
                rules(OnOffEnum.OFF, WhiteBlackEnum.WHITE, ""));
        assertTrue(service.canAccess("1.2.3.4"));
        assertTrue(service.canAccess("9.9.9.9"));
    }

    @Test
    public void whiteListWithBlankAddressesDeniesAll() {
        FirewallFilterService service = new FirewallFilterService();
        service.loaded = new FirewallFilterService.LoadedFirewallRules(
                rules(OnOffEnum.ON, WhiteBlackEnum.WHITE, null));
        assertFalse(service.canAccess("1.2.3.4"));
    }

    @Test
    public void getFirewallRulesReflectsLoadedSnapshot() {
        FirewallRulesEntity entity = rules(OnOffEnum.ON, WhiteBlackEnum.WHITE, "1.2.3.4");
        FirewallFilterService service = new FirewallFilterService();
        assertNull(service.getFirewallRules());
        service.loaded = new FirewallFilterService.LoadedFirewallRules(entity);
        assertSame(entity, service.getFirewallRules());
    }

    @Test
    public void savingRecreatesAMissingRuleRowAndReloadsTheSnapshot() {
        // The one-row table behind the mapper: it starts empty, as when the seeded row was deleted
        AtomicReference<FirewallRulesEntity> row = new AtomicReference<>();
        FirewallRulesMapper mapper = (FirewallRulesMapper) Proxy.newProxyInstance(
                FirewallFilterServiceTest.class.getClassLoader(), new Class<?>[]{FirewallRulesMapper.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "selectById":
                            return row.get();
                        case "updateById":
                            if (null == row.get()) {
                                return 0;
                            }
                            row.set((FirewallRulesEntity) args[0]);
                            return 1;
                        case "insert":
                            row.set((FirewallRulesEntity) args[0]);
                            return 1;
                        default:
                            return null;
                    }
                });
        FirewallRulesDao dao = new FirewallRulesDao();
        DataTaskTestSupport.setField(dao, "firewallRulesMapper", mapper);
        FirewallFilterService service = new FirewallFilterService();
        DataTaskTestSupport.setField(service, "firewallRulesDao", dao);

        service.init();
        assertNull("the seeded rule row is gone", service.getFirewallRules());
        assertFalse("no row = deny all, fail-closed", service.canAccess("1.2.3.4"));

        UpdateFirewallRulesRequest request = new UpdateFirewallRulesRequest();
        request.setStatus(OnOffEnum.ON);
        request.setMode(WhiteBlackEnum.WHITE);
        request.setAddresses("1.2.3.4\n 5.6.7.8 ");
        service.updateFirewallRules(request);

        assertEquals("the gateway only ever reads id=1", Long.valueOf(1L), row.get().getId());
        assertNotNull("the page reads the recreated row back", service.getFirewallRules());
        assertEquals(WhiteBlackEnum.WHITE, service.getFirewallRules().getMode());
        assertTrue(service.canAccess("1.2.3.4"));
        assertTrue(service.canAccess("5.6.7.8"));
        assertFalse(service.canAccess("9.9.9.9"));
    }
    @Test
    public void unloadedLazyLoadSucceedsOnFirstAttempt() {
        FirewallRulesEntity entity = rules(OnOffEnum.ON, WhiteBlackEnum.BLACK, "1.2.3.4");
        FirewallFilterService service = new FirewallFilterService() {
            @Override
            public void refresh() {
                this.loaded = new LoadedFirewallRules(entity);
            }
        };
        assertFalse(service.isLoaded());
        // Cold path triggers lazy loading; after success, evaluation follows the rules
        assertFalse(service.canAccess("1.2.3.4"));
        assertTrue(service.canAccess("5.6.7.8"));
    }

    @Test
    public void unloadedWithinBackoffFailsFast() {
        FirewallFilterService service = new FirewallFilterService() {
            @Override
            public void refresh() {
                throw new IllegalStateException("db down");
            }
        };
        service.retryBackoffMillis = 5000L;
        // First attempt: the underlying exception is thrown as-is and the failure time is recorded
        try {
            service.canAccess("1.2.3.4");
            fail("should throw on first lazy load failure");
        } catch (IllegalStateException e) {
            // Expected: refresh's underlying exception
        }
        // Within the backoff window: no DB access, fail fast
        try {
            service.canAccess("1.2.3.4");
            fail("should fail fast within backoff window");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("not loaded"));
        }
    }

    @Test
    public void backoffWindowExpiresAndRetries() {
        FirewallFilterService service = new FirewallFilterService() {
            @Override
            public void refresh() {
                throw new IllegalStateException("db down");
            }
        };
        service.retryBackoffMillis = 5000L;
        try {
            service.canAccess("1.2.3.4");
            fail("should throw");
        } catch (IllegalStateException e) {
            // First failure
        }
        // Rewind the failure time so the backoff window expires; the next call retries (throwing the underlying exception again instead of fail-fast)
        service.lastLoadFailedAtMillis = System.currentTimeMillis() - 6000L;
        try {
            service.canAccess("1.2.3.4");
            fail("should throw again after window expiry");
        } catch (IllegalStateException e) {
            assertTrue(String.valueOf(e.getMessage()).contains("db down"));
        }
    }

    // ------------------------------------------------------------------
    // Rules that cannot be used: the gateway fails closed on them
    //
    // None of the cases below builds LoadedFirewallRules by hand. Each one goes through init() /
    // refresh() / updateFirewallRules() — the path the gateway really takes — with a
    // FirewallRulesDao (the real one) behind it.

    /** Stands in for the metadata DB: refresh() reads whatever the row currently holds. */
    private static class StubFirewallRulesDao extends FirewallRulesDao {
        volatile FirewallRulesEntity row;

        @Override
        public FirewallRulesEntity getFirewallRules() {
            return row;
        }
    }

    /** The one-row table behind the mapper: what the gateway reads back after a save. */
    private static class OneRowTable implements InvocationHandler {
        final AtomicReference<FirewallRulesEntity> row = new AtomicReference<>();
        final AtomicInteger reads = new AtomicInteger();

        FirewallRulesMapper mapper() {
            return (FirewallRulesMapper) Proxy.newProxyInstance(
                    FirewallFilterServiceTest.class.getClassLoader(), new Class<?>[]{FirewallRulesMapper.class},
                    this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "selectById":
                    reads.incrementAndGet();
                    return row.get();
                case "updateById":
                case "insert":
                    row.set((FirewallRulesEntity) args[0]);
                    return 1;
                default:
                    return null;
            }
        }
    }

    /** A gateway after its startup load, with the given row behind it. */
    private static FirewallFilterService startedWith(FirewallRulesEntity row) {
        StubFirewallRulesDao dao = new StubFirewallRulesDao();
        dao.row = row;
        FirewallFilterService service = new FirewallFilterService();
        DataTaskTestSupport.setField(service, "firewallRulesDao", dao);
        service.init();
        return service;
    }

    private static void assertAdmits(FirewallFilterService service, String... addresses) {
        for (String address : addresses) {
            assertTrue(address + " must pass", service.canAccess(address));
        }
    }

    private static void assertDenies(FirewallFilterService service, String... addresses) {
        for (String address : addresses) {
            assertFalse(address + " must be denied", service.canAccess(address));
        }
    }

    /**
     * A rule that is switched on but carries no mode cannot be evaluated as either list. It is not
     * read as "off": nobody passes, not even an address the row happens to list. (The stored row is
     * still handed to the page, so the administrator can see what is wrong with it.)
     */
    @Test
    public void enabledRuleWithoutAModeDeniesEveryone() {
        FirewallFilterService service = startedWith(rules(OnOffEnum.ON, null, "1.2.3.4\n5.6.7.8"));

        assertTrue("the row was read and kept", service.isLoaded());
        assertNull("the page still sees the stored row", service.getFirewallRules().getMode());
        assertDenies(service, "1.2.3.4", "5.6.7.8", "9.9.9.9");
    }

    /**
     * A gateway whose startup load goes through the real DAO and the real enum type handler the
     * mapper declares for the mode column, with the column holding {@code storedMode}.
     */
    private static FirewallFilterService startedReadingMode(final String storedMode) {
        ResultSet resultSet = (ResultSet) Proxy.newProxyInstance(
                FirewallFilterServiceTest.class.getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> {
                    if ("getString".equals(method.getName())) {
                        return storedMode;
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("toString".equals(method.getName())) {
                        return "stubResultSet";
                    }
                    return null;
                });
        FirewallRulesMapper mapper = (FirewallRulesMapper) Proxy.newProxyInstance(
                FirewallFilterServiceTest.class.getClassLoader(), new Class<?>[]{FirewallRulesMapper.class},
                (proxy, method, args) -> {
                    if ("selectById".equals(method.getName())) {
                        // what MyBatis does for FirewallRulesEntity.mode: EnumTypeHandler reads the column
                        return new EnumTypeHandler<>(WhiteBlackEnum.class).getResult(resultSet, "mode");
                    }
                    return null;
                });
        FirewallRulesDao dao = new FirewallRulesDao();
        DataTaskTestSupport.setField(dao, "firewallRulesMapper", mapper);
        FirewallFilterService service = new FirewallFilterService();
        DataTaskTestSupport.setField(service, "firewallRulesDao", dao);
        service.init();
        return service;
    }

    /** Whether the failure goes back to the enum lookup of exactly this stored value. */
    private static boolean refusedByEnumLookup(Throwable failure, String storedMode) {
        for (Throwable cause = failure; null != cause; cause = cause.getCause()) {
            if (cause instanceof IllegalArgumentException
                    && String.valueOf(cause.getMessage()).contains(storedMode)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A mode column that is neither WHITE nor BLACK — a hand-edited value, or a blank one — must
     * never be read as an open or as an empty list. It never becomes a rule at all: the type handler
     * the mapper declares refuses it and the load throws. What remains is the unloaded state, and
     * the gateway fails closed on it (the caller answers 503): canAccess never says yes. A rule that
     * half-loaded here would be worse than none.
     */
    @Test
    public void modeThatIsNeitherWhiteNorBlackCannotBeLoadedAndAdmitsNobody() {
        for (String storedMode : new String[]{"GREY", "   ", "white"}) {
            FirewallFilterService service = startedReadingMode(storedMode);

            // the type handler refuses the value, and with it the load itself
            try {
                service.refresh();
                fail("stored mode '" + storedMode + "' must not be loadable");
            } catch (RuntimeException e) {
                assertTrue("what refuses is the enum lookup of the stored value, not the fake: " + e,
                        refusedByEnumLookup(e, storedMode));
            }
            assertFalse("stored mode '" + storedMode + "': nothing must be loaded", service.isLoaded());
            assertNull("the page must not be shown a rule that does not exist", service.getFirewallRules());
            for (String address : new String[]{"1.2.3.4", "9.9.9.9"}) {
                Boolean answer = null;
                try {
                    answer = service.canAccess(address);
                } catch (RuntimeException e) {
                    // the failed load surfaces on the request; the gateway turns it into a 503
                }
                assertTrue("stored mode '" + storedMode + "' must never admit " + address,
                        !Boolean.TRUE.equals(answer));
            }
        }
    }

    /**
     * An enabled white list without one usable address lets nobody in: an empty or blank list is not
     * "no restriction". Whoever asks is refused.
     */
    @Test
    public void enabledWhiteListWithoutUsableAddressesAdmitsNobody() {
        for (String addresses : new String[]{null, "", " \n \n", "\t"}) {
            FirewallFilterService service = startedWith(rules(OnOffEnum.ON, WhiteBlackEnum.WHITE, addresses));

            assertTrue("the rule itself is valid and loaded for '" + addresses + "'", service.isLoaded());
            assertDenies(service, "1.2.3.4", "127.0.0.1", "9.9.9.9");
        }
    }

    /**
     * The mirror image, pinned as what the code does: an enabled black list without addresses keeps
     * nobody out, because nothing is on it — the firewall is on and open. That is the meaning of a
     * black list (and the reason a white list answers the opposite way above), not a fail-open bug:
     * a rule "ON, BLACK, no addresses" is not a lockdown, and whoever wants one must say WHITE.
     */
    @Test
    public void enabledBlackListWithoutAddressesKeepsNobodyOut() {
        for (String addresses : new String[]{null, "", " \n "}) {
            FirewallFilterService service = startedWith(rules(OnOffEnum.ON, WhiteBlackEnum.BLACK, addresses));

            assertTrue(service.isLoaded());
            assertAdmits(service, "1.2.3.4", "9.9.9.9");
        }
    }

    /** OFF means open, whatever else the row holds — a missing mode or a senseless address list included. */
    @Test
    public void disabledRuleIsOpenWhateverElseItHolds() {
        Object[][] rows = {
                {null, null},
                {WhiteBlackEnum.WHITE, null},
                {WhiteBlackEnum.WHITE, "1.2.3.4"},
                {WhiteBlackEnum.BLACK, " \n "}};
        for (Object[] row : rows) {
            FirewallFilterService service = startedWith(
                    rules(OnOffEnum.OFF, (WhiteBlackEnum) row[0], (String) row[1]));

            assertTrue(service.isLoaded());
            assertEquals("the row is kept for the page", OnOffEnum.OFF, service.getFirewallRules().getStatus());
            assertAdmits(service, "1.2.3.4", "9.9.9.9");
        }
    }

    /**
     * The way out of an unusable rule is the management page: a save re-reads the row through the
     * same refresh, so the gateway follows it without a restart — closing again just as fast.
     */
    @Test
    public void savingADifferentRuleReplacesAnUnusableOneWithoutRestart() {
        OneRowTable table = new OneRowTable();
        table.row.set(rules(OnOffEnum.ON, null, null)); // as a hand-edited row may look
        FirewallRulesDao dao = new FirewallRulesDao();
        DataTaskTestSupport.setField(dao, "firewallRulesMapper", table.mapper());
        FirewallFilterService service = new FirewallFilterService();
        DataTaskTestSupport.setField(service, "firewallRulesDao", dao);
        service.init();
        assertDenies(service, "1.2.3.4", "9.9.9.9");

        UpdateFirewallRulesRequest request = new UpdateFirewallRulesRequest();
        request.setStatus(OnOffEnum.OFF);
        service.updateFirewallRules(request);
        assertAdmits(service, "1.2.3.4", "9.9.9.9");

        request = new UpdateFirewallRulesRequest();
        request.setStatus(OnOffEnum.ON);
        request.setMode(WhiteBlackEnum.WHITE);
        request.setAddresses("1.2.3.4");
        service.updateFirewallRules(request);
        assertAdmits(service, "1.2.3.4");
        assertDenies(service, "9.9.9.9");

        assertEquals("the startup load, then one reload per save", 3, table.reads.get());
    }

    private FirewallRulesEntity rules(OnOffEnum status, WhiteBlackEnum mode, String addresses) {
        return FirewallRulesEntity.builder()
                .id(1L)
                .status(status)
                .mode(mode)
                .addresses(addresses)
                .build();
    }

}
