// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.handler;

import com.cs.testing.PreparedStatements;
import com.cs.testing.PreparedStatements.Capturing;
import com.cs.testing.ResultSets;
import org.junit.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class ParamMapHandlerTest {

    @Test
    public void testSetNonNullParameterWritesJson() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("k", 1);
        new ParamMapHandler().setNonNullParameter(ps.statement(), 1, value, null);
        assertEquals("{\"k\":1}", ps.last());

        new ParamMapHandler().setNonNullParameter(ps.statement(), 1, null, null);
        assertNull(ps.last());
        new ParamMapHandler().setNonNullParameter(ps.statement(), 1, new HashMap<String, Object>(), null);
        assertNull(ps.last());
    }

    @Test
    public void testGetNullableResultVariants() throws Exception {
        ParamMapHandler handler = new ParamMapHandler();
        Map<String, Object> parsed = handler.getNullableResult(ResultSets.row("col", "{\"k\":1}"), "col");
        assertEquals(1, parsed.get("k"));
        assertEquals(1, handler.getNullableResult(ResultSets.row("col", "{\"k\":1}"), 1).get("k"));
        assertTrue(handler.getNullableResult(ResultSets.row("col", null), "col").isEmpty());
        assertTrue(handler.getNullableResult(ResultSets.row("col", ""), "col").isEmpty());
    }
}
