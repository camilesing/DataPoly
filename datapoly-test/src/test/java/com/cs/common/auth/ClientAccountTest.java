// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.auth;

import com.cs.common.enums.DurationTimeEnum;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The one judge of client expiry ({@link ClientAccount#isExpired}), driven with an explicit clock so
 * that every edge of the deadline is a plain input: the boundary second itself, the seconds around
 * it, the extreme values a row can carry, and the rows that carry no deadline at all. The filter and
 * token tests reach the judge only through whole requests, a minute before or an hour after the
 * deadline. Plus the one promise the view makes about its secret.
 */
public class ClientAccountTest {

    private static final long NOW = 1_700_000_000L;

    /** A positive expire_at is an absolute deadline, and the client dies the second it is reached. */
    @Test
    public void aPositiveDeadlineExpiresTheSecondItIsReached() {
        assertFalse("one second before the deadline",
                ClientAccount.isExpired(DurationTimeEnum.TIME_VALUE, NOW + 1, NOW));
        assertTrue("the deadline second itself",
                ClientAccount.isExpired(DurationTimeEnum.TIME_VALUE, NOW, NOW));
        assertTrue("one second after the deadline",
                ClientAccount.isExpired(DurationTimeEnum.TIME_VALUE, NOW - 1, NOW));
    }

    /** The stored expiry kind does not soften a deadline that is really on the row. */
    @Test
    public void aPositiveDeadlineIsJudgedWhateverTheExpiryKindSays() {
        for (DurationTimeEnum kind : DurationTimeEnum.values()) {
            assertTrue(kind.name(), ClientAccount.isExpired(kind, NOW, NOW));
            assertFalse(kind.name(), ClientAccount.isExpired(kind, NOW + 1, NOW));
        }
    }

    /** No positive expire_at means never expired — except for a time-limited client, which counts as expired. */
    @Test
    public void noDeadlineMeansNeverExpiredExceptForATimeLimitedClient() {
        for (Long noDeadline : new Long[]{null, 0L, -1L, Long.MIN_VALUE}) {
            for (DurationTimeEnum kind : DurationTimeEnum.values()) {
                assertEquals("expire_at=" + noDeadline + " with " + kind, DurationTimeEnum.TIME_VALUE == kind,
                        ClientAccount.isExpired(kind, noDeadline, NOW));
            }
        }
    }

    /** The smallest positive deadline is over at any realistic clock, the largest still ahead; the clock at its ends. */
    @Test
    public void theExtremeDeadlinesAreJudgedLikeAnyOther() {
        assertTrue(ClientAccount.isExpired(DurationTimeEnum.FOR_EVER, 1L, NOW));
        assertFalse(ClientAccount.isExpired(DurationTimeEnum.FOR_EVER, Long.MAX_VALUE, NOW));
        assertTrue(ClientAccount.isExpired(DurationTimeEnum.FOR_EVER, 1L, Long.MAX_VALUE));
        assertFalse(ClientAccount.isExpired(DurationTimeEnum.TIME_VALUE, Long.MAX_VALUE, 1L));
    }

    /** A row without an expiry kind is judged by its deadline alone, and is never expired without one. */
    @Test
    public void aMissingExpiryKindAloneNeverMeansExpired() {
        assertFalse(ClientAccount.isExpired(null, null, NOW));
        assertFalse(ClientAccount.isExpired(null, 0L, NOW));
        assertTrue(ClientAccount.isExpired(null, NOW, NOW));
    }

    /** The view is handed to extensions and lands in logs: its text never carries the secret. */
    @Test
    public void theTextOfTheViewNeverCarriesTheSecret() {
        ClientAccount account = ClientAccount.builder().id(1L).name("client").appKey("key")
                .appSecret("s3cret-with-a-tail").authType("token").expireDuration(DurationTimeEnum.FOR_EVER)
                .expireAt(-1L).build();
        String text = account.toString();
        assertFalse(text, text.contains("s3cret"));
        assertTrue("everything else is still readable: " + text, text.contains("client") && text.contains("key"));
    }
}
