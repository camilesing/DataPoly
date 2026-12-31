// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.handler;

import com.cs.common.dto.OutParam;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.testing.PreparedStatements;
import com.cs.testing.PreparedStatements.Capturing;
import com.cs.testing.ResultSets;
import org.junit.Test;

import java.util.ArrayList;

import static org.junit.Assert.*;

public class ListOutputHandlerTest {

    @Test
    public void testSetNonNullParameterWritesJson() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        OutParam param = new OutParam();
        param.setName("o");
        param.setType(ParamTypeEnum.STRING);
        new ListOutputHandler().setNonNullParameter(ps.statement(), 1,
                new ArrayList<>(java.util.Collections.singletonList(param)), null);
        // exact JSON layout is Jackson-defined; assert on the parsed round-trip instead
        OutParam written = com.cs.persistence.util.JsonUtils.toBeanList((String) ps.last(), OutParam.class).get(0);
        assertEquals("o", written.getName());
        assertEquals(ParamTypeEnum.STRING, written.getType());
    }

    @Test
    public void testSetNonNullParameterNullAndEmptyLists() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        new ListOutputHandler().setNonNullParameter(ps.statement(), 1, null, null);
        assertNull(ps.last());
        new ListOutputHandler().setNonNullParameter(ps.statement(), 1, new ArrayList<OutParam>(), null);
        assertNull(ps.last());
    }

    @Test
    public void testGetNullableResultVariants() throws Exception {
        ListOutputHandler handler = new ListOutputHandler();
        assertEquals("o", handler.getNullableResult(
                ResultSets.row("col", "[{\"name\":\"o\",\"type\":\"STRING\"}]", false), "col").get(0).getName());
        assertEquals("by index", "o",
                handler.getNullableResult(ResultSets.row("col", "[{\"name\":\"o\"}]", false), 1).get(0).getName());
        assertNull(handler.getNullableResult(ResultSets.row("col", null, true), "col"));
        assertTrue(handler.getNullableResult(ResultSets.row("col", "", false), "col").isEmpty());
    }
}
