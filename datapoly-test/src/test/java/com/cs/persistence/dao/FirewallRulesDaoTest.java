// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.dao;

import com.cs.common.enums.OnOffEnum;
import com.cs.common.enums.WhiteBlackEnum;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.entity.FirewallRulesEntity;
import com.cs.persistence.mapper.FirewallRulesMapper;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.Assert.*;

/**
 * The firewall state is a single fixed row (id=1): reads fetch it by that id and writes
 * target it — including the toggle shortcuts that only patch the status column. A save
 * whose row has gone missing recreates it instead of answering "0 updated" in silence.
 */
public class FirewallRulesDaoTest {

    /** Records the mapper calls and doubles as the one-row table behind them. */
    private static class Recorder {
        final Map<String, List<Object[]>> calls = new LinkedHashMap<>();
        /** What the fixed row holds right now; null means the row does not exist. */
        FirewallRulesEntity row;
        /** Rows a driver reports for updateById while the row exists: some answer 0 when nothing changed. */
        int updatedWhenRowExists = 1;

        @SuppressWarnings("unchecked")
        <M> M create(Class<M> type) {
            return (M) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (p, m, a) -> {
                        calls.computeIfAbsent(m.getName(), k -> new ArrayList<>()).add(a);
                        switch (m.getName()) {
                            case "selectById":
                                return row;
                            case "updateById":
                                if (null == row) {
                                    return 0;
                                }
                                row = (FirewallRulesEntity) a[0];
                                return updatedWhenRowExists;
                            case "insert":
                                row = (FirewallRulesEntity) a[0];
                                return 1;
                            default:
                                Class<?> rt = m.getReturnType();
                                if (rt == boolean.class) {
                                    return false;
                                }
                                if (rt == int.class) {
                                    return 0;
                                }
                                if (rt == long.class) {
                                    return 0L;
                                }
                                return null;
                        }
                    });
        }

        Object[] argsOf(String method) {
            return calls.get(method).get(0);
        }

        int count(String method) {
            return calls.getOrDefault(method, Collections.emptyList()).size();
        }
    }

    private Recorder recorder;
    private FirewallRulesDao dao;

    @BeforeClass
    public static void initEntityMetadata() {
        com.cs.persistence.PersistenceTestSupport.initTableInfo(FirewallRulesEntity.class);
    }

    @Before
    public void setUp() {
        recorder = new Recorder();
        dao = new FirewallRulesDao();
        DataTaskTestSupport.setField(dao, "firewallRulesMapper", recorder.create(FirewallRulesMapper.class));
    }

    @Test
    public void getFirewallRulesReadsTheSingleFixedRow() {
        dao.getFirewallRules();
        assertEquals(Long.valueOf(1L), recorder.argsOf("selectById")[0]);
    }

    @Test
    public void togglesPatchOnlyTheStatusColumn() {
        dao.turnOn();
        assertEquals(Long.valueOf(1L), recorder.argsOf("updateStatus")[0]);
        assertEquals(OnOffEnum.ON, recorder.argsOf("updateStatus")[1]);

        dao.turnOff();
        Object[] offArgs = recorder.calls.get("updateStatus").get(1);
        assertEquals(Long.valueOf(1L), offArgs[0]);
        assertEquals(OnOffEnum.OFF, offArgs[1]);
    }

    @Test
    public void updateRebuildsTheWholeFixedRow() {
        recorder.row = FirewallRulesEntity.builder()
                .id(1L).status(OnOffEnum.OFF).mode(WhiteBlackEnum.BLACK).addresses("10.0.0.1").build();

        dao.update(OnOffEnum.ON, WhiteBlackEnum.WHITE, "10.0.0.0/8,192.168.0.0/16");

        FirewallRulesEntity written = (FirewallRulesEntity) recorder.argsOf("updateById")[0];
        assertEquals(Long.valueOf(1L), written.getId());
        assertEquals(OnOffEnum.ON, written.getStatus());
        assertEquals(WhiteBlackEnum.WHITE, written.getMode());
        assertEquals("10.0.0.0/8,192.168.0.0/16", written.getAddresses());
        assertEquals("an existing row is updated in place", 0, recorder.count("insert"));
    }

    @Test
    public void updateRecreatesTheMissingFixedRowFromTheSubmittedValues() {
        // the seeded row was deleted: updateById reaches nothing and the save used to be silently lost
        recorder.row = null;

        dao.update(OnOffEnum.ON, WhiteBlackEnum.WHITE, "1.2.3.4\n5.6.7.8");

        assertEquals(1, recorder.count("insert"));
        FirewallRulesEntity inserted = (FirewallRulesEntity) recorder.argsOf("insert")[0];
        assertEquals("the gateway reads id=1, so the row must come back under the same id",
                Long.valueOf(1L), inserted.getId());
        assertEquals(OnOffEnum.ON, inserted.getStatus());
        assertEquals(WhiteBlackEnum.WHITE, inserted.getMode());
        assertEquals("1.2.3.4\n5.6.7.8", inserted.getAddresses());
        assertEquals(inserted, dao.getFirewallRules());
    }

    @Test
    public void updateDoesNotReinsertARowThatMerelyStayedUnchanged() {
        recorder.row = FirewallRulesEntity.builder()
                .id(1L).status(OnOffEnum.ON).mode(WhiteBlackEnum.WHITE).addresses("1.2.3.4").build();
        recorder.updatedWhenRowExists = 0;

        dao.update(OnOffEnum.ON, WhiteBlackEnum.WHITE, "1.2.3.4");

        // 0 affected rows is not proof the row is gone: a duplicate insert would fail on the primary key
        assertEquals(0, recorder.count("insert"));
        assertEquals(1, recorder.count("updateById"));
        assertEquals(1, recorder.count("selectById"));
    }

}
