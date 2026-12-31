// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import com.cs.common.auth.ClientAccount;
import com.cs.common.enums.DurationTimeEnum;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.exec.ExecutorMetadataCache;
import com.cs.persistence.dao.AppClientDao;
import com.cs.persistence.entity.AppClientEntity;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * The client-row view handed to authenticators: the auth type is normalized, the expiry travels with it
 * (the filter judges every algorithm by it), a hit is served from the metadata cache while a miss is not.
 */
public class ClientAccountLookupTest {

    private static final long EXPIRE_AT = 1700000000L;

    @Test
    public void mapsTheRowIntoTheAccountViewIncludingTheExpiry() {
        AppClientEntity row = row(DurationTimeEnum.TIME_VALUE, EXPIRE_AT);
        row.setAuthType(" hmac ");
        ClientAccountLookup lookup = lookupReturning("ak", row);

        ClientAccount account = lookup.findByAppKey("ak");

        assertEquals(Long.valueOf(7L), account.getId());
        assertEquals("app", account.getName());
        assertEquals("ak", account.getAppKey());
        assertEquals("s3cret", account.getAppSecret());
        assertEquals("the stored type is trimmed", "hmac", account.getAuthType());
        assertEquals(DurationTimeEnum.TIME_VALUE, account.getExpireDuration());
        assertEquals(Long.valueOf(EXPIRE_AT), account.getExpireAt());
    }

    @Test
    public void rowWithoutAnAuthTypeIsTheBuiltInToken() {
        ClientAccountLookup lookup = lookupReturning("ak", row(DurationTimeEnum.FOR_EVER, -1L));

        ClientAccount account = lookup.findByAppKey("ak");

        assertEquals("token", account.getAuthType());
        assertEquals(Long.valueOf(-1L), account.getExpireAt());
    }

    @Test
    public void blankOrUnknownKeyResolvesToNoAccount() {
        ClientAccountLookup lookup = lookupReturning("ak", row(DurationTimeEnum.FOR_EVER, -1L));

        assertNull(lookup.findByAppKey(null));
        assertNull(lookup.findByAppKey(" "));
        assertNull(lookup.findByAppKey("ghost"));
    }

    @Test
    public void aHitIsCachedAndAMissIsNot() {
        CountingDao dao = new CountingDao("ak", row(DurationTimeEnum.FOR_EVER, -1L));
        ClientAccountLookup lookup = new ClientAccountLookup();
        DataTaskTestSupport.setField(lookup, "appClientDao", dao);
        ExecutorMetadataCache cache = new ExecutorMetadataCache();
        // without Spring the @Value fields default to 0: no TTL and a maximum size of 0 evicts on every write
        DataTaskTestSupport.setField(cache, "ttlSeconds", 60L);
        DataTaskTestSupport.setField(cache, "maximumSize", 100);
        cache.init();
        DataTaskTestSupport.setField(lookup, "executorMetadataCache", cache);

        // each lookup maps the cached row afresh; what the cache saves is the read behind it
        assertEquals(lookup.findByAppKey("ak"), lookup.findByAppKey("ak"));
        assertEquals("the second hit is served from the cache", 1, dao.reads.get());

        assertNull(lookup.findByAppKey("ghost"));
        assertNull(lookup.findByAppKey("ghost"));
        assertEquals("a client created after a failed request must be seen at once", 3, dao.reads.get());
    }

    private static AppClientEntity row(DurationTimeEnum expireDuration, Long expireAt) {
        return AppClientEntity.builder()
                .id(7L)
                .name("app")
                .appKey("ak")
                .appSecret("s3cret")
                .expireDuration(expireDuration)
                .expireAt(expireAt)
                .build();
    }

    private static ClientAccountLookup lookupReturning(String key, AppClientEntity row) {
        ClientAccountLookup lookup = new ClientAccountLookup();
        DataTaskTestSupport.setField(lookup, "appClientDao", new CountingDao(key, row));
        // no init(): the cache stays absent and every lookup goes to the loader
        DataTaskTestSupport.setField(lookup, "executorMetadataCache", new ExecutorMetadataCache());
        return lookup;
    }

    private static final class CountingDao extends AppClientDao {
        private final String key;
        private final AppClientEntity row;
        final AtomicInteger reads = new AtomicInteger();

        private CountingDao(String key, AppClientEntity row) {
            this.key = key;
            this.row = row;
        }

        @Override
        public AppClientEntity getByAppKey(String appKey) {
            reads.incrementAndGet();
            return appKey.equals(key) ? row : null;
        }
    }
}
