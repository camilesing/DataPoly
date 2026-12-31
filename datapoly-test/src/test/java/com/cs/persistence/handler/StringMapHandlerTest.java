// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.handler;

import com.cs.testing.PreparedStatements;
import com.cs.testing.PreparedStatements.Capturing;
import com.cs.testing.ResultSets;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class StringMapHandlerTest {

    @Test
    public void testSetNonNullParameterWritesJson() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        Map<String, String> value = new LinkedHashMap<>();
        value.put("k", "v");
        new StringMapHandler().setNonNullParameter(ps.statement(), 1, value, null);
        assertEquals("{\"k\":\"v\"}", ps.last());
    }

    @Test
    public void testGetNullableResultVariants() throws Exception {
        StringMapHandler handler = new StringMapHandler();
        Map<String, String> parsed = handler.getNullableResult(ResultSets.row("col", "{\"k\":\"v\"}"), "col");
        assertEquals("v", parsed.get("k"));

        Map<String, String> byIndex = handler.getNullableResult(ResultSets.row("col", "{\"k\":\"v2\"}"), 1);
        assertEquals("v2", byIndex.get("k"));

        assertEquals(0, handler.getNullableResult(ResultSets.row("col", null), "col").size());
        assertEquals(0, handler.getNullableResult(ResultSets.row("col", ""), "col").size());

        assertEquals("v3", handler.getNullableResult(ResultSets.callableStatement("{\"k\":\"v3\"}"), 1).get("k"));
    }
}
