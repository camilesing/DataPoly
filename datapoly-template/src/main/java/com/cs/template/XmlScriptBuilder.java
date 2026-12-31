// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

import org.apache.ibatis.builder.*;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.parsing.*;
import org.apache.ibatis.scripting.defaults.RawSqlSource;
import org.apache.ibatis.scripting.xmltags.*;
import org.apache.ibatis.session.Configuration;
import org.w3c.dom.*;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class XmlScriptBuilder extends BaseBuilder {

    /**
     * The dynamic tags this builder implements — the complete set of names that count as markup in
     * template text ({@link SqlXmlTexts} keeps everything else, a bare {@code <} and {@code &}
     * included, as literal SQL). Case sensitive, like XML. A name added here without a handler
     * fails at construction.
     */
    public static final Set<String> DYNAMIC_TAGS = Collections.unmodifiableSet(new LinkedHashSet<>(
            Arrays.asList("trim", "where", "set", "foreach", "if", "choose", "when", "otherwise", "bind")));

    private final XNode context;
    private boolean isDynamic;
    private final Class<?> parameterType;
    private final Map<String, NodeHandler> nodeHandlerMap = new HashMap<>();

    public XmlScriptBuilder(Configuration configuration, XNode context) {
        this(configuration, context, null);
    }

    public XmlScriptBuilder(Configuration configuration, XNode context, Class<?> parameterType) {
        super(configuration);
        this.context = context;
        this.parameterType = parameterType;
        initNodeHandlerMap();
    }


    private void initNodeHandlerMap() {
        for (String tag : DYNAMIC_TAGS) {
            nodeHandlerMap.put(tag, newHandler(tag));
        }
    }

    private NodeHandler newHandler(String tag) {
        switch (tag) {
            case "trim":
                return new TrimHandler();
            case "where":
                return new WhereHandler();
            case "set":
                return new SetHandler();
            case "foreach":
                return new ForEachHandler();
            case "if":
                return new IfHandler();
            case "choose":
                return new ChooseHandler();
            case "when":
                return new IfHandler();
            case "otherwise":
                return new OtherwiseHandler();
            case "bind":
                return new BindHandler();
            default:
                throw new IllegalStateException("No node handler for dynamic tag: " + tag);
        }
    }

    public SqlSource parseScriptNode(Map<String, Boolean> inputParams) {
        MixedSqlNode rootSqlNode = parseDynamicTags(context, inputParams);
        SqlSource sqlSource;
        if (isDynamic) {
            sqlSource = new DynamicSqlSource(configuration, rootSqlNode);
        } else {
            sqlSource = new RawSqlSource(configuration, rootSqlNode, parameterType);
        }
        return sqlSource;
    }

    protected MixedSqlNode parseDynamicTags(XNode node, Map<String, Boolean> inputParams) {
        List<SqlNode> contents = new ArrayList<>();
        NodeList children = node.getNode().getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            XNode child = node.newXNode(children.item(i));
            if (child.getNode().getNodeType() == Node.CDATA_SECTION_NODE || child.getNode().getNodeType() == Node.TEXT_NODE) {
                String data = child.getStringBody("");
                TextSqlNode textSqlNode = new TextSqlNode(data);
                if (textSqlNode.isDynamic()) {
                    contents.add(textSqlNode);
                    isDynamic = true;
                } else {
                    contents.add(new StaticTextSqlNode(data));
                }
                if (!"foreach".equalsIgnoreCase(node.getName())) {
                    storeParameter(data, inputParams);
                }
            } else if (child.getNode().getNodeType() == Node.ELEMENT_NODE) {
                String nodeName = child.getNode().getNodeName();
                NodeHandler handler = nodeHandlerMap.get(nodeName);
                if (handler == null) {
                    throw new BuilderException("Unknown element <" + nodeName + "> in SQL statement.");
                }
                handler.handleNode(child, contents, inputParams);
                isDynamic = true;
            }
        }
        return new MixedSqlNode(contents);
    }

    private void storeParameter(String text, Map<String, Boolean> inputParams) {
        List<String> openTokens = Arrays.asList("${", "#{");
        String closeToken = "}";
        for (String openToken : openTokens) {
            new GenericTokenParser(openToken, closeToken,
                    (name) -> {
                        // the content of a ${} token is an OGNL expression too
                        if ("${".equals(openToken)) {
                            TemplateExpressions.check("${}", name);
                        }
                        inputParams.putIfAbsent(name, false);
                        return name;
                    })
                    .parse(text);
        }
    }

    private interface NodeHandler {

        void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams);
    }

    private class BindHandler implements NodeHandler {

        public BindHandler() {
            // Prevent Synthetic Access
        }

        @Override
        public void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams) {
            final String name = nodeToHandle.getStringAttribute("name");
            final String expression = nodeToHandle.getStringAttribute("value");
            TemplateExpressions.check("bind value", expression);
            final VarDeclSqlNode node = new VarDeclSqlNode(name, expression);
            targetContents.add(node);
        }

    }

    private class TrimHandler implements NodeHandler {

        public TrimHandler() {
            // Prevent Synthetic Access
        }

        @Override
        public void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams) {
            MixedSqlNode mixedSqlNode = parseDynamicTags(nodeToHandle, inputParams);
            String prefix = nodeToHandle.getStringAttribute("prefix");
            String prefixOverrides = nodeToHandle.getStringAttribute("prefixOverrides");
            String suffix = nodeToHandle.getStringAttribute("suffix");
            String suffixOverrides = nodeToHandle.getStringAttribute("suffixOverrides");
            TrimSqlNode trim = new TrimSqlNode(configuration, mixedSqlNode, prefix, prefixOverrides, suffix, suffixOverrides);
            targetContents.add(trim);
        }
    }

    private class WhereHandler implements NodeHandler {

        public WhereHandler() {
            // Prevent Synthetic Access
        }

        @Override
        public void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams) {
            MixedSqlNode mixedSqlNode = parseDynamicTags(nodeToHandle, inputParams);
            WhereSqlNode where = new WhereSqlNode(configuration, mixedSqlNode);
            targetContents.add(where);
        }
    }

    private class SetHandler implements NodeHandler {

        public SetHandler() {
            // Prevent Synthetic Access
        }

        @Override
        public void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams) {
            MixedSqlNode mixedSqlNode = parseDynamicTags(nodeToHandle, inputParams);
            SetSqlNode set = new SetSqlNode(configuration, mixedSqlNode);
            targetContents.add(set);
        }
    }

    /**
     * A {@code #{id}} nested in an {@code <if>}, {@code <choose>} or {@code <trim>} inside the foreach body is
     * registered by {@link #parseDynamicTags} under its own name — its parent there is not the foreach, and
     * the body's own text does not reach into child elements. It is the loop variable all the same: folded
     * into the collection like one written directly in the body, so {@code getParameterNames()} stops
     * reporting a top-level parameter that does not exist at run time.
     */
    private void foldNestedItemReferences(Map<String, Boolean> inputParams, Set<String> namesBefore, String item,
                                          String collection, Pattern itemLiteral) {
        for (String param : new ArrayList<>(inputParams.keySet())) {
            if (namesBefore.contains(param)) {
                continue;
            }
            boolean itemReference = param.equals(item)
                    || param.startsWith(item + ".") || param.startsWith(item + "[");
            if (!itemReference) {
                continue;
            }
            inputParams.remove(param);
            String name = itemLiteral.matcher(param).replaceFirst(Matcher.quoteReplacement(collection));
            if (!collection.equals(name)) {
                inputParams.put(name, false);
            }
        }
    }

    private class ForEachHandler implements NodeHandler {

        public ForEachHandler() {
            // Prevent Synthetic Access
        }

        @Override
        public void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams) {
            // what the body registers under the loop variable's own name (nested in <if>/<choose>/<trim>)
            // is folded into the collection below; the names known before tell which ones those are
            Set<String> namesBefore = new HashSet<>(inputParams.keySet());
            MixedSqlNode mixedSqlNode = parseDynamicTags(nodeToHandle, inputParams);
            String collection = nodeToHandle.getStringAttribute("collection");
            TemplateExpressions.check("foreach collection", collection);
            String item = nodeToHandle.getStringAttribute("item");
            if (null == collection || collection.isEmpty() || null == item || item.isEmpty()) {
                // MyBatis needs both; without them the template only failed later, as a bare NPE
                throw new BuilderException("<foreach> needs both the collection and the item attribute");
            }
            Boolean nullable = nodeToHandle.getBooleanAttribute("nullable");
            String index = nodeToHandle.getStringAttribute("index");
            String open = nodeToHandle.getStringAttribute("open");
            String close = nodeToHandle.getStringAttribute("close");
            String separator = nodeToHandle.getStringAttribute("separator");

            inputParams.put(collection, true);

            // extract object item
            Map<String, Boolean> objectItems = new LinkedHashMap<>();
            storeParameter(nodeToHandle.getStringBody(), objectItems);
            // the item name is matched literally; as a regular expression "id[" was a syntax error
            Pattern itemLiteral = Pattern.compile(Pattern.quote(item));
            foldNestedItemReferences(inputParams, namesBefore, item, collection, itemLiteral);
            for (Map.Entry<String, Boolean> entry : objectItems.entrySet()) {
                String param = entry.getKey();
                if (null != param && param.length() > 0) {
                    // Only the item itself and what hangs off it ('id', 'id.name', 'id[0]') is attributed to the
                    // collection. A parameter that merely starts with the item name ('idType.name' for item 'id')
                    // is another parameter and keeps its name, as every other parameter in the body does.
                    boolean itemReference = param.equals(item)
                            || param.startsWith(item + ".") || param.startsWith(item + "[");
                    String name = itemReference
                            ? itemLiteral.matcher(param).replaceFirst(Matcher.quoteReplacement(collection))
                            : param;
                    if (!collection.equals(name)) {
                        inputParams.put(name, false);
                    }
                }
            }

            ForEachSqlNode forEachSqlNode = new ForEachSqlNode(configuration, mixedSqlNode, collection, nullable, index, item,
                    open, close, separator);
            targetContents.add(forEachSqlNode);
        }
    }

    private class IfHandler implements NodeHandler {

        public IfHandler() {
            // Prevent Synthetic Access
        }

        @Override
        public void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams) {
            MixedSqlNode mixedSqlNode = parseDynamicTags(nodeToHandle, inputParams);
            String test = nodeToHandle.getStringAttribute("test");
            if (null == test || test.trim().isEmpty()) {
                // MyBatis needs it; without it the template only failed later, as an opaque expression error
                throw new BuilderException("<if>/<when> needs the test attribute");
            }
            TemplateExpressions.check("test", test);
            IfSqlNode ifSqlNode = new IfSqlNode(mixedSqlNode, test);
            targetContents.add(ifSqlNode);
        }
    }

    private class OtherwiseHandler implements NodeHandler {

        public OtherwiseHandler() {
            // Prevent Synthetic Access
        }

        @Override
        public void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams) {
            MixedSqlNode mixedSqlNode = parseDynamicTags(nodeToHandle, inputParams);
            targetContents.add(mixedSqlNode);
        }
    }

    private class ChooseHandler implements NodeHandler {

        public ChooseHandler() {
            // Prevent Synthetic Access
        }

        @Override
        public void handleNode(XNode nodeToHandle, List<SqlNode> targetContents, Map<String, Boolean> inputParams) {
            List<SqlNode> whenSqlNodes = new ArrayList<>();
            List<SqlNode> otherwiseSqlNodes = new ArrayList<>();
            handleWhenOtherwiseNodes(nodeToHandle, whenSqlNodes, otherwiseSqlNodes, inputParams);
            SqlNode defaultSqlNode = getDefaultSqlNode(otherwiseSqlNodes);
            ChooseSqlNode chooseSqlNode = new ChooseSqlNode(whenSqlNodes, defaultSqlNode);
            targetContents.add(chooseSqlNode);
        }

        private void handleWhenOtherwiseNodes(XNode chooseSqlNode, List<SqlNode> ifSqlNodes, List<SqlNode> defaultSqlNodes,
                                              Map<String, Boolean> inputParams) {
            List<XNode> children = chooseSqlNode.getChildren();
            for (XNode child : children) {
                String nodeName = child.getNode().getNodeName();
                NodeHandler handler = nodeHandlerMap.get(nodeName);
                if (handler instanceof IfHandler) {
                    handler.handleNode(child, ifSqlNodes, inputParams);
                } else if (handler instanceof OtherwiseHandler) {
                    handler.handleNode(child, defaultSqlNodes, inputParams);
                }
            }
        }

        private SqlNode getDefaultSqlNode(List<SqlNode> defaultSqlNodes) {
            SqlNode defaultSqlNode = null;
            if (defaultSqlNodes.size() == 1) {
                defaultSqlNode = defaultSqlNodes.get(0);
            } else if (defaultSqlNodes.size() > 1) {
                throw new BuilderException("Too many default (otherwise) elements in choose statement.");
            }
            return defaultSqlNode;
        }
    }

}