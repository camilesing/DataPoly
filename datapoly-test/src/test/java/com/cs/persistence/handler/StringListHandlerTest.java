// Use of this source code is governed by a BSD-style license
package com.cs.persistence.handler;

import com.cs.testing.PreparedStatements;
import com.cs.testing.PreparedStatements.Capturing;
import com.cs.testing.ResultSets;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

public class StringListHandlerTest {

    @Test
    public void testSetNonNullParameterWritesJson() throws Exception {
        Capturing ps = PreparedStatements.capturing();
        new StringListHandler().setNonNullParameter(ps.statement(), 1, Arrays.asList("a", "b"), null);
        assertEquals("[\"a\",\"b\"]", ps.last());
    }

    @Test
    public void testGetNullableResultVariants() throws Exception {
        StringListHandler handler = new StringListHandler();
        assertEquals(Arrays.asList("a", "b"), handler.getNullableResult(ResultSets.row("col", "[\"a\",\"b\"]"), "col"));
        assertEquals(Arrays.asList("a"), handler.getNullableResult(ResultSets.row("col", "[\"a\"]"), 1));
        assertTrue(handler.getNullableResult(ResultSets.row("col", null), "col").isEmpty());
        assertTrue(handler.getNullableResult(ResultSets.row("col", ""), "col").isEmpty());

        assertEquals(Arrays.asList("c"), handler.getNullableResult(ResultSets.callableStatement("[\"c\"]"), 1));
    }
}
