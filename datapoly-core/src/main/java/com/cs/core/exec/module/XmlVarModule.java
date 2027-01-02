// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.Comment;
import com.cs.core.exec.annotation.Module;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Service;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * XML for scripts: {@code xml.parse(text)} into JDK Maps/Lists — {@code @name} attributes, repeated children as
 * Lists, leaf text or {@code #text}, namespaces ignored; DTD/XXE refused; limits 64 deep, 100,000 elements, 10 MB.
 */
@NoArgsConstructor
@Service
@Module(XmlVarModule.VAR_NAME)
public class XmlVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "xml";

    static final int MAX_DEPTH = 64;
    static final int MAX_NODES = 100_000;
    static final int MAX_CHARS = 10 * 1024 * 1024;
    /** The key of a leaf's text when the leaf also carries attributes (DOM's spelling; an XML name cannot start with #). */
    static final String TEXT_KEY = "#text";

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    /**
     * The document as plain Maps and Lists; {@code null} text answers {@code null}. Empty, malformed, DTD,
     * external-entity and over-limit text are argument errors.
     */
    @Comment("comment.xml.parse")
    public Object parse(@Comment("comment.param.text") String text) {
        if (null == text) {
            return null;
        }
        if (text.length() > MAX_CHARS) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "xml.parse: the text is " + text.length() + " characters, over the limit of " + MAX_CHARS);
        }
        if (text.trim().isEmpty()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "xml.parse: the text is empty");
        }
        if (containsDoctype(text)) {
            // the reader's own properties already keep a DTD from doing anything (entities stay undeclared, nothing is
            // fetched); refusing the document outright spares every reader's own reading of what a DTD may do
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "xml.parse: a DTD is not allowed (no entity declarations, no external subsets)");
        }
        XMLInputFactory factory = XMLInputFactory.newInstance();
        configure(factory);
        XMLStreamReader reader;
        try {
            reader = factory.createXMLStreamReader(new StringReader(text));
        } catch (XMLStreamException e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "xml.parse: the text is not an XML document: " + e.getMessage());
        }
        try {
            return readDocument(reader);
        } catch (XMLStreamException e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "xml.parse: " + e.getMessage());
        } finally {
            try {
                reader.close();
            } catch (XMLStreamException ignored) {
                // closing a StringReader's stream has nothing left to fail
            }
        }
    }

    /** {@code <!DOCTYPE} in any spelling, even inside a comment: a document that mentions it is refused, nothing is guessed. */
    static boolean containsDoctype(String text) {
        return text.regionMatches(true, 0, "<!DOCTYPE", 0, 9) || text.toLowerCase(java.util.Locale.ROOT).contains("<!doctype");
    }

    /** No DTDs, no external entities, no resolution, secure processing: the three the JDK's factory all know. */
    static void configure(XMLInputFactory factory) {
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        try {
            factory.setProperty(XMLConstants.FEATURE_SECURE_PROCESSING, Boolean.TRUE);
        } catch (IllegalArgumentException e) {
            // a factory without the feature: the two properties above already close the doors
        }
        factory.setXMLResolver((publicID, systemID, baseURI, namespace) -> {
            throw new XMLStreamException("an external entity is not resolved");
        });
    }

    private Object readDocument(XMLStreamReader reader) throws XMLStreamException {
        int event = reader.getEventType();
        while (event != XMLStreamConstants.START_ELEMENT && reader.hasNext()) {
            if (event == XMLStreamConstants.CHARACTERS && !reader.isWhiteSpace()) {
                throw new XMLStreamException("text before the root element");
            }
            event = reader.next();
        }
        if (event != XMLStreamConstants.START_ELEMENT) {
            throw new XMLStreamException("no root element");
        }
        int[] nodes = {0};
        Object root = readElement(reader, nodes, 1);
        while (reader.hasNext()) {
            event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                throw new XMLStreamException("a second root element");
            }
            if (event == XMLStreamConstants.CHARACTERS && !reader.isWhiteSpace()) {
                throw new XMLStreamException("text after the root element");
            }
        }
        return root;
    }

    /** Reads the element the reader is positioned on through its END_ELEMENT; the position is the reader's. */
    private Object readElement(XMLStreamReader reader, int[] nodes, int depth) throws XMLStreamException {
        if (depth > MAX_DEPTH) {
            throw new XMLStreamException("the document is deeper than " + MAX_DEPTH + " elements");
        }
        if (++nodes[0] > MAX_NODES) {
            throw new XMLStreamException("the document has more than " + MAX_NODES + " elements");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            map.put("@" + reader.getAttributeName(i).getLocalPart(), reader.getAttributeValue(i));
        }
        StringBuilder text = new StringBuilder();
        boolean hasChildren = false;
        while (true) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                hasChildren = true;
                String name = reader.getName().getLocalPart();
                putChild(map, name, readElement(reader, nodes, depth + 1));
            } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA
                    || event == XMLStreamConstants.SPACE) {
                text.append(reader.getText());
            } else if (event == XMLStreamConstants.COMMENT || event == XMLStreamConstants.PROCESSING_INSTRUCTION) {
                // not part of the data
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                break;
            } else {
                throw new XMLStreamException("unexpected event " + event);
            }
        }
        String content = text.toString().trim();
        if (!hasChildren) {
            if (map.isEmpty()) {
                return content;
            }
            if (!content.isEmpty()) {
                map.put(TEXT_KEY, content);
            }
        }
        return map;
    }

    /** One child is its value, a repeated name a List in document order. */
    private static void putChild(Map<String, Object> map, String name, Object child) {
        Object existing = map.get(name);
        if (null == existing) {
            map.put(name, child);
        } else if (existing instanceof List) {
            ((List<Object>) existing).add(child);
        } else {
            List<Object> list = new ArrayList<>(2);
            list.add(existing);
            list.add(child);
            map.put(name, list);
        }
    }
}
