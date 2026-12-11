// Copyright tang.  All rights reserved.
// Use of this source code is governed by a BSD-style license
package com.cs.core.gateway;

import com.cs.common.enums.*;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.dto.UpdateFirewallRulesRequest;
import com.cs.persistence.dao.FirewallRulesDao;
import com.cs.persistence.entity.FirewallRulesEntity;
import com.cs.persistence.mapper.FirewallRulesMapper;
import org.junit.Test;

import java.lang.reflect.Proxy;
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

    private FirewallRulesEntity rules(OnOffEnum status, WhiteBlackEnum mode, String addresses) {
        return FirewallRulesEntity.builder()
                .id(1L)
                .status(status)
                .mode(mode)
                .addresses(addresses)
                .build();
    }

}
