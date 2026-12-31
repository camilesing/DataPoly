// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.handler;

import com.cs.common.enums.DataTypeFormatEnum;
import com.cs.testing.PreparedStatements;
import com.cs.testing.PreparedStatements.Capturing;
import com.cs.testing.ResultSets;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class FormatMapHandlerTest {

    @Test
    public void testSetNonNullParameterWritesJson() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        Map<DataTypeFormatEnum, String> value = new HashMap<>();
        value.put(DataTypeFormatEnum.DATE, "yyyy/MM/dd");
        new FormatMapHandler().setNonNullParameter(ps.statement(), 1, value, null);
        assertEquals("{\"DATE\":\"yyyy/MM/dd\"}", ps.last());

        new FormatMapHandler().setNonNullParameter(ps.statement(), 1, null, null);
        assertNull(ps.last());
        new FormatMapHandler().setNonNullParameter(ps.statement(), 1, new HashMap<DataTypeFormatEnum, String>(), null);
        assertNull(ps.last());
    }

    @Test
    public void testGetNullableResultVariants() throws Exception {
        FormatMapHandler handler = new FormatMapHandler();
        Map<DataTypeFormatEnum, String> parsed =
                handler.getNullableResult(ResultSets.row("col", "{\"DATE\":\"yyyy/MM/dd\"}"), "col");
        assertEquals("yyyy/MM/dd", parsed.get(DataTypeFormatEnum.DATE));
        assertEquals("by index", "yyyy/MM/dd",
                handler.getNullableResult(ResultSets.row("col", "{\"DATE\":\"yyyy/MM/dd\"}"), 1)
                        .get(DataTypeFormatEnum.DATE));
        assertTrue(handler.getNullableResult(ResultSets.row("col", null), "col").isEmpty());
        assertTrue(handler.getNullableResult(ResultSets.row("col", ""), "col").isEmpty());
    }
}
