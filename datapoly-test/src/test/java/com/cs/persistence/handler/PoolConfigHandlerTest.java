// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.handler;

import com.cs.persistence.entity.PoolConfig;
import com.cs.testing.PreparedStatements;
import com.cs.testing.PreparedStatements.Capturing;
import com.cs.testing.ResultSets;
import org.junit.Test;

import static org.junit.Assert.*;

public class PoolConfigHandlerTest {

    @Test
    public void testSetNonNullParameterWritesJson() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        PoolConfig config = PoolConfig.builder().maximumPoolSize(7).minimumIdle(3).build();
        new PoolConfigHandler().setNonNullParameter(ps.statement(), 1, config, null);
        PoolConfig written = com.cs.persistence.util.JsonUtils.toBeanObject((String) ps.last(), PoolConfig.class);
        assertEquals(Integer.valueOf(7), written.getMaximumPoolSize());
        assertEquals(Integer.valueOf(3), written.getMinimumIdle());
    }

    @Test
    public void testGetNullableResultDefaultsAndParses() throws Exception {
        PoolConfigHandler handler = new PoolConfigHandler();
        // literals on purpose: the defaults used to be expected by asking PoolConfig.DEFAULT — the
        // very object under test — so whatever it said passed
        PoolConfig byDefault = handler.getNullableResult(ResultSets.row("col", null), "col");
        assertEquals(Integer.valueOf(10), byDefault.getMaximumPoolSize());
        assertEquals(Integer.valueOf(10), byDefault.getMinimumIdle());
        assertEquals(Long.valueOf(3600000L), byDefault.getMaxLifetime());
        assertEquals(Long.valueOf(60000L), byDefault.getConnectionTimeout());
        assertEquals(Integer.valueOf(60000), byDefault.getIdleTimeout());
        assertEquals(Integer.valueOf(10),
                handler.getNullableResult(ResultSets.row("col", ""), 1).getMaximumPoolSize());
        PoolConfig parsed = handler.getNullableResult(
                ResultSets.row("col", "{\"maximumPoolSize\":9,\"minimumIdle\":4}"), "col");
        assertEquals(Integer.valueOf(9), parsed.getMaximumPoolSize());
        assertEquals(Integer.valueOf(4), parsed.getMinimumIdle());
    }
}
