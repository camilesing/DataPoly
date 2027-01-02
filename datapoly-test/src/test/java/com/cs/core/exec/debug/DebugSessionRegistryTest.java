// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.debug;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

/** The registry (B2): bounded, evicted idle, a session answers to its own user only. */
public class DebugSessionRegistryTest {

    private final DebugSessionRegistry registry = DebugSessionRegistry.getInstance();

    @After
    public void cleanUp() {
        registry.clear();
    }

    @Test
    public void aSessionAnswersToItsOwnUserOnly() {
        DebugSession session = registry.open("alice");
        Assert.assertSame(session, registry.get(session.getId(), "alice"));
        Assert.assertNull("someone else's session is not found", registry.get(session.getId(), "mallory"));
        Assert.assertNull("a caller without a name gets nothing", registry.get(session.getId(), null));
        Assert.assertNull(registry.get("no-such-id", "alice"));
        Assert.assertNull(registry.get(null, "alice"));
        try {
            registry.open(null);
            Assert.fail("a session without an owner cannot be opened");
        } catch (IllegalArgumentException expected) {
            // the name is required
        }
    }

    /** Round 3, C3: a stream ticket is the session's user's, lives 30 s, and is spent on first use. */
    @Test
    public void aStreamTicketIsBoundToTheSessionItsUserAndOneUse() {
        DebugSession session = registry.open("alice");
        DebugSession other = registry.open("alice");
        Assert.assertNull("no ticket for someone else's session", registry.issueTicket(session.getId(), "mallory"));
        Assert.assertEquals(0, registry.tickets());
        String ticket = registry.issueTicket(session.getId(), "alice");
        Assert.assertNotNull(ticket);
        Assert.assertEquals(1, registry.tickets());
        Assert.assertSame("the ticket opens the stream of its own session", session, registry.redeemTicket(session.getId(), ticket));
        Assert.assertNull("spent on first use: a reconnect fetches a new one", registry.redeemTicket(session.getId(), ticket));
        Assert.assertEquals(0, registry.tickets());
        String wrongSession = registry.issueTicket(other.getId(), "alice");
        Assert.assertNull("a ticket is for one session", registry.redeemTicket(session.getId(), wrongSession));
        Assert.assertNull(registry.redeemTicket(session.getId(), null));
        Assert.assertNull(registry.redeemTicket(session.getId(), "forged"));
        // the bound: the oldest ticket goes first
        for (int i = 0; i < DebugSessionRegistry.MAX_TICKETS + 5; i++) {
            registry.issueTicket(session.getId(), "alice");
        }
        Assert.assertEquals(DebugSessionRegistry.MAX_TICKETS, registry.tickets());
    }
    @Test
    public void theBoundEvictsTheOldestThatIsOverAndNeverMoreThanTheBound() {
        DebugSession[] sessions = new DebugSession[DebugSessionRegistry.MAX_SESSIONS];
        for (int i = 0; i < DebugSessionRegistry.MAX_SESSIONS; i++) {
            sessions[i] = registry.open("alice");
        }
        Assert.assertEquals(DebugSessionRegistry.MAX_SESSIONS, registry.size());
        // every one still running: the next opening evicts the first, running or not
        DebugSession over = registry.open("alice");
        Assert.assertEquals(DebugSessionRegistry.MAX_SESSIONS, registry.size());
        Assert.assertNull("the first one went", registry.get(sessions[0].getId(), "alice"));
        Assert.assertNotNull(registry.get(over.getId(), "alice"));
        // the oldest that is over goes first when there is one
        DebugSession second = sessions[1];
        registry.end(second, false, false, System.currentTimeMillis());
        DebugSession another = registry.open("alice");
        Assert.assertNull("the finished one was the one evicted", registry.get(second.getId(), "alice"));
        Assert.assertNotNull("the running ones stayed", registry.get(sessions[2].getId(), "alice"));
        Assert.assertEquals(another.size(), 0);
    }

    @Test
    public void theSweepDropsWhatIsOverAndIdleAndKeepsTheRunningOnes() {
        DebugSession running = registry.open("alice");
        DebugSession over = registry.open("alice");
        registry.end(over, false, false, System.currentTimeMillis());
        Assert.assertEquals("a finished session is not idle yet", 0, registry.sweep());
        Assert.assertNotNull(registry.get(over.getId(), "alice"));
        // its end is moved back beyond the idle TTL
        com.cs.testing.ReflectionTestSupport.setField(over, "endedAt",
                System.currentTimeMillis() - DebugSessionRegistry.IDLE_MILLIS - 1000L);
        Assert.assertEquals(1, registry.sweep());
        Assert.assertNull(over.getId() + " is gone", registry.get(over.getId(), "alice"));
        Assert.assertNotNull("the running one is never idle", registry.get(running.getId(), "alice"));
    }

    @Test
    public void endUninstallsTheListener() {
        DebugSession session = registry.open("alice");
        com.cs.core.exec.logger.DebugExecuteLogger.init();
        try {
            session.install();
            com.cs.core.exec.logger.DebugExecuteLogger.add("reaches the session");
            Assert.assertEquals(2, session.size());
            registry.end(session, false, false, System.currentTimeMillis());
            com.cs.core.exec.logger.DebugExecuteLogger.add("reaches nothing");
            Assert.assertEquals("the done event is the last", 3, session.size());
            Assert.assertEquals(DebugSession.State.DONE, session.getState());
        } finally {
            com.cs.core.exec.logger.DebugExecuteLogger.clear();
        }
    }
}
