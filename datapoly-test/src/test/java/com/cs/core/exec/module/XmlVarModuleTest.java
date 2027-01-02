// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The xml module (round 3, A3): the Map/List mapping, namespaces, mixed content and the refusals — malformed,
 * DTD/XXE and the three limits.
 */
public class XmlVarModuleTest {

    private final XmlVarModule xml = new XmlVarModule();

    @Test
    public void varModuleNameIsXml() {
        Assert.assertEquals("xml", xml.getVarModuleName());
        Assert.assertNull("null text answers null", xml.parse(null));
    }

    @Test
    public void aDocumentBecomesMapsAndListsWithAttributesUnderAtKeys() {
        Map<?, ?> doc = (Map<?, ?>) xml.parse("<?xml version=\"1.0\"?><order id=\"7\" priority=\"high\">"
                + "<!-- a comment --><customer><name>Ann</name><email>a@x.io</email></customer>"
                + "<item sku=\"A1\">apple</item><item sku=\"B2\">pear</item><item sku=\"C3\"/>"
                + "<note> mixed <b>bold</b> tail </note><total> 12.5 </total></order>");
        Assert.assertEquals(LinkedHashMap.class, doc.getClass());
        // the root's name is dropped, its attributes merged at the top
        Assert.assertEquals("7", doc.get("@id"));
        Assert.assertEquals("high", doc.get("@priority"));
        Assert.assertFalse(doc.containsKey("order"));
        Map<?, ?> customer = (Map<?, ?>) doc.get("customer");
        Assert.assertEquals("Ann", customer.get("name"));
        Assert.assertEquals("a@x.io", customer.get("email"));
        // a repeated child is a List in document order; a leaf with attributes and text is a Map, an empty one a Map without text
        List<?> items = (List<?>) doc.get("item");
        Assert.assertEquals(ArrayList.class, items.getClass());
        Assert.assertEquals(3, items.size());
        Assert.assertEquals(Arrays.asList("A1", "apple"), Arrays.asList(((Map<?, ?>) items.get(0)).get("@sku"), ((Map<?, ?>) items.get(0)).get("#text")));
        Assert.assertEquals("pear", ((Map<?, ?>) items.get(1)).get("#text"));
        Assert.assertEquals(Collections.singletonMap("@sku", "C3"), items.get(2));
        // mixed content: the text between children is ignored, the children kept
        Assert.assertEquals(Collections.singletonMap("b", "bold"), doc.get("note"));
        // a leaf without attributes is its trimmed text; everything is a string, numbers included
        Assert.assertEquals("12.5", doc.get("total"));
        Assert.assertEquals(String.class, doc.get("total").getClass());
    }

    @Test
    public void leavesNamespacesAloneAndReadsCdataAndEmptyLeaves() {
        Object doc = xml.parse("<ns:root xmlns:ns=\"http://x\" xmlns:o=\"http://o\"><o:a o:rev=\"2\"><![CDATA[ raw <text> ]]></o:a><b/><c></c><d>  </d></ns:root>");
        Map<?, ?> map = (Map<?, ?>) doc;
        Assert.assertEquals("local names only: namespaces are ignored", Arrays.asList("a", "b", "c", "d"), new ArrayList<>(map.keySet()));
        Assert.assertEquals("raw <text>", ((Map<?, ?>) map.get("a")).get("#text"));
        Assert.assertEquals("2", ((Map<?, ?>) map.get("a")).get("@rev"));
        Assert.assertEquals("", map.get("b"));
        Assert.assertEquals("", map.get("c"));
        Assert.assertEquals("a whitespace-only leaf is the empty string", "", map.get("d"));
        // a bare leaf as the root is its text
        Assert.assertEquals("just text", xml.parse("<a>just text</a>"));
    }

    @Test
    public void emptyMalformedAndMultiRootDocumentsAreArgumentErrors() {
        for (String bad : Arrays.asList("", "   ", "not xml", "<a><b></a>", "<a/><b/>", "x<a/>", "<a/>x")) {
            try {
                xml.parse(bad);
                Assert.fail("must be refused: [" + bad + "]");
            } catch (CommonException e) {
                Assert.assertEquals("[" + bad + "]", ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
                Assert.assertTrue("[" + bad + "] " + e.getMessage(), e.getMessage().startsWith("xml.parse:"));
            }
        }
    }

    @Test
    public void dtdsAndExternalEntitiesAreRefusedBeforeAnythingIsRead() {
        String xxe = "<!DOCTYPE a [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]><a>&xxe;</a>";
        String laughs = "<!DOCTYPE lolz [<!ENTITY lol \"lol\"><!ENTITY lol2 \"&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;\">]><a>&lol2;</a>";
        String external = "<!DOCTYPE a SYSTEM \"http://169.254.169.254/latest/meta-data/\"><a/>";
        for (String bad : Arrays.asList(xxe, laughs, external)) {
            try {
                xml.parse(bad);
                Assert.fail("a DTD must be refused");
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
                Assert.assertTrue(e.getMessage(), e.getMessage().startsWith("xml.parse:"));
            }
        }
        // an undeclared entity without a DTD is refused by the reader as well
        try {
            xml.parse("<a>&nope;</a>");
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void depthNodesAndSizeAreBounded() {
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < XmlVarModule.MAX_DEPTH; i++) {
            deep.append("<a>");
        }
        StringBuilder closers = new StringBuilder();
        for (int i = 0; i < XmlVarModule.MAX_DEPTH; i++) {
            closers.append("</a>");
        }
        Assert.assertEquals(LinkedHashMap.class, xml.parse(deep + closers.toString()).getClass());
        try {
            xml.parse(deep + "<a/>" + closers);
            Assert.fail("one element deeper than the limit");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("deeper than"));
        }
        StringBuilder wide = new StringBuilder("<r>");
        for (int i = 0; i < XmlVarModule.MAX_NODES - 2; i++) {
            wide.append("<a/>");
        }
        xml.parse(wide + "</r>");
        try {
            xml.parse(wide + "<a/><a/></r>");
            Assert.fail("two elements over the node limit");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("more than"));
        }
        char[] big = new char[XmlVarModule.MAX_CHARS + 1];
        java.util.Arrays.fill(big, ' ');
        try {
            xml.parse("<a>" + new String(big) + "</a>");
            Assert.fail("over the size limit");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("over the limit of"));
        }
    }
}
