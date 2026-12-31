// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.extractor;

import com.cs.testing.ServletTestSupport;
import org.junit.Test;
import org.springframework.http.MediaType;

import jakarta.servlet.ServletInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.Assert.*;

public class JsonHttpRequestBodyExtractorTest {

    private ServletInputStream stream(String body) {
        return ServletTestSupport.inputStream(body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void testSupportOnlyJson() {
        JsonHttpRequestBodyExtractor extractor = new JsonHttpRequestBodyExtractor();
        assertTrue(extractor.support(MediaType.APPLICATION_JSON));
        assertTrue(extractor.support(MediaType.parseMediaType("application/json;charset=UTF-8")));
        assertFalse(extractor.support(MediaType.TEXT_PLAIN));
        assertFalse(extractor.support(MediaType.APPLICATION_FORM_URLENCODED));
        assertFalse(extractor.support(null));
    }

    @Test
    public void testReadFlatObject() {
        Map<String, Object> result = new JsonHttpRequestBodyExtractor().read(
                StandardCharsets.UTF_8, stream("{\"a\":1,\"b\":\"x\",\"c\":true}"));
        assertEquals(3, result.size());
        // USE_LONG_FOR_INTS: integer literals become Long
        assertEquals(Long.valueOf(1), result.get("a"));
        assertEquals("x", result.get("b"));
        assertEquals(Boolean.TRUE, result.get("c"));
    }

    @Test
    public void testReadNestedStructures() {
        Map<String, Object> result = new JsonHttpRequestBodyExtractor().read(
                StandardCharsets.UTF_8, stream("{\"arr\":[1,2],\"obj\":{\"k\":\"v\"}}"));
        assertEquals(java.util.Arrays.asList(1L, 2L), result.get("arr"));
        @SuppressWarnings("unchecked")
        Map<String, Object> nested = (Map<String, Object>) result.get("obj");
        assertEquals("v", nested.get("k"));
    }

    @Test
    public void testReadBlankAndScalarBodiesYieldEmptyMap() {
        JsonHttpRequestBodyExtractor extractor = new JsonHttpRequestBodyExtractor();
        assertTrue(extractor.read(StandardCharsets.UTF_8, stream("   ")).isEmpty());
        assertTrue(extractor.read(StandardCharsets.UTF_8, stream("42")).isEmpty());
        assertTrue(extractor.read(StandardCharsets.UTF_8, stream("[1,2]")).isEmpty());
    }
}
