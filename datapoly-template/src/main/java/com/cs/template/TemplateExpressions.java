// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

import org.apache.ibatis.builder.BuilderException;
import org.apache.ibatis.ognl.ASTChain;
import org.apache.ibatis.ognl.ASTConst;
import org.apache.ibatis.ognl.ASTCtor;
import org.apache.ibatis.ognl.ASTEval;
import org.apache.ibatis.ognl.ASTMethod;
import org.apache.ibatis.ognl.ASTProperty;
import org.apache.ibatis.ognl.ASTStaticField;
import org.apache.ibatis.ognl.ASTStaticMethod;
import org.apache.ibatis.ognl.Node;
import org.apache.ibatis.ognl.Ognl;
import org.apache.ibatis.ognl.OgnlException;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * What a template expression may say. {@code test}, {@code bind value}, {@code foreach collection} and a
 * {@code ${}} token are handed to OGNL as written, and OGNL understands static references, constructors
 * and reflective navigation — enough for an API author to read files and environment variables on the
 * executor host, which is exactly what the script sandbox (S1) exists to prevent.
 *
 * <p>The verdict is taken on OGNL's own syntax tree, i.e. by the very parser MyBatis evaluates with:
 * property paths, literals, operators and methods on the request's own values are untouched. What is
 * matched is a name as it is written: a property name ({@code x.class} and {@code x['class']} alike)
 * and a method name, which OGNL keeps as a parse-time constant. A property name that is only computed
 * when the template runs ({@code x['cla' + 'ss']}, {@code x[someVar]}) cannot be matched here, so it is
 * not matched — it is rejected: a property is read through a literal or not at all. That costs
 * {@code map[key]} with a variable key, deliberately: the alternative is a blacklist that a runtime
 * name simply walks around.
 */
final class TemplateExpressions {

    /** Methods that hand out classes, class loaders or reflective handles. */
    private static final Set<String> REFLECTION_METHODS = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList("getClass", "getClassLoader", "forName", "newInstance", "loadClass",
                    "getMethod", "getMethods", "getDeclaredMethod", "getDeclaredMethods",
                    "getField", "getFields", "getDeclaredField", "getDeclaredFields",
                    "getConstructor", "getConstructors", "getDeclaredConstructor",
                    "getResource", "getResourceAsStream")));

    /**
     * Navigation paths to the same: {@code x.class} and {@code x['class']} both lead to a Class;
     * {@code classLoader}, {@code protectionDomain} (which hands out the class loader and the code
     * location) and {@code contextClassLoader} lead on from one.
     */
    private static final Set<String> REFLECTION_PROPERTIES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("class", "classLoader", "protectionDomain", "contextClassLoader")));

    /**
     * {@link #REFLECTION_PROPERTIES} as a rejection names them, in a fixed order. Spelled from the set
     * and not by hand, so the message cannot list members the code no longer blocks — or omit ones it does.
     */
    private static final String FORBIDDEN_MEMBERS = String.join(", ", new TreeSet<>(REFLECTION_PROPERTIES));

    private TemplateExpressions() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * @param attribute    where the expression sits, for the message ({@code test}, {@code bind value}, …)
     * @param expression   the expression exactly as written
     * @throws BuilderException when the expression is not parseable or reaches for a forbidden construct
     */
    static void check(String attribute, String expression) {
        if (null == expression || expression.trim().isEmpty()) {
            return;
        }
        Node root;
        try {
            root = (Node) Ognl.parseExpression(expression);
        } catch (OgnlException e) {
            throw new BuilderException("Invalid " + attribute + " expression: " + expression, e);
        }
        String verdict = verdict(root);
        if (null != verdict) {
            throw new BuilderException(
                    "Template " + attribute + " expression may not use " + verdict + ": " + expression);
        }
    }

    private static String verdict(Node node) {
        if (node instanceof ASTStaticMethod || node instanceof ASTStaticField) {
            return "a static reference (@class@member)";
        }
        if (node instanceof ASTCtor) {
            return "a constructor (new)";
        }
        if (node instanceof ASTEval) {
            return "expression evaluation";
        }
        if (node instanceof ASTMethod && REFLECTION_METHODS.contains(((ASTMethod) node).getMethodName())) {
            return "the reflective method " + ((ASTMethod) node).getMethodName() + "()";
        }
        if (node instanceof ASTProperty) {
            return propertyVerdict((ASTProperty) node);
        }
        for (int i = 0; i < node.jjtGetNumChildren(); i++) {
            String verdict = verdict(node.jjtGetChild(i));
            if (null != verdict) {
                return verdict;
            }
        }
        return null;
    }

    /**
     * The verdict on one property access, or null when it is allowed. The name must be readable here, at
     * parse time, to be checked against the member blacklist: {@code x.class} and {@code x['class']} are,
     * and a literal index is ({@code x[0]} — a number cannot name a member). Anything else in brackets
     * ({@code x[someVar]}, {@code x['cla' + 'ss']}, {@code x[map.key]}, {@code x[-1]}) is computed when
     * the template runs, so it is rejected whatever it would compute.
     */
    private static String propertyVerdict(ASTProperty property) {
        if (property.jjtGetNumChildren() == 0) {
            return null;
        }
        Node name = property.jjtGetChild(0);
        String access = written(property);
        if (!(name instanceof ASTConst)) {
            return "a property name that is not a literal (rejected for security reasons: " + access
                    + " is computed when the template runs and could then name one of the forbidden members "
                    + FORBIDDEN_MEMBERS + ", which hand out a Class or a class loader"
                    + "; write the key as a literal, name['key'] or name.key)";
        }
        if (REFLECTION_PROPERTIES.contains(String.valueOf(((ASTConst) name).getValue()))) {
            return "the reflective property " + name + " (rejected for security reasons: " + access
                    + " names one of the forbidden members " + FORBIDDEN_MEMBERS
                    + ", which hand out a Class or a class loader)";
        }
        return null;
    }

    /**
     * The access as OGNL prints it — {@code name["class"]} for the author's {@code name['class']} — on the
     * path it sits on, because {@code name["classLoader"]} and {@code other["classLoader"]} differ in
     * exactly that context. OGNL keeps no source positions, so this rendering is the closest to what the
     * author wrote; the full expression follows it in the message anyway.
     */
    private static String written(ASTProperty property) {
        return String.valueOf(property.jjtGetParent() instanceof ASTChain
                ? property.jjtGetParent() : property.jjtGetChild(0));
    }
}
