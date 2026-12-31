// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.template;

import org.apache.ibatis.builder.BuilderException;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/**
 * Template expressions ({@code test}, {@code bind value}, {@code foreach collection} and {@code ${}}) are
 * evaluated by OGNL with its whole vocabulary unless the builder says otherwise: static references,
 * constructors and reflective access would let an API author read files and environment variables on
 * the executor host. They are rejected when the template is parsed — at save time already.
 */
public class TemplateExpressionPolicyTest {

    /**
     * What every sandbox rejection says ({@code "Template … expression may not use …"}). The
     * exception type alone proves nothing: XML that does not parse and an OGNL expression that
     * does not parse throw the very same BuilderException, and "rejected for some reason" is
     * not what the tests here claim — they claim the sandbox said no.
     */
    private static final String SANDBOX_VERDICT = "may not use";

    private static void assertSandboxVerdict(BuilderException rejection, String template) {
        assertTrue("the template must be rejected by the sandbox, not for another reason — "
                + template + " -> " + rejection.getMessage(),
                String.valueOf(rejection.getMessage()).contains(SANDBOX_VERDICT));
    }

    private static void assertRejectedAtSave(String template) {
        try {
            new XmlSqlTemplate(template).getParameterNames();
            fail("expected the template to be rejected: " + template);
        } catch (BuilderException expected) {
            assertSandboxVerdict(expected, template);
        }
    }

    private static void assertRejectedAtRender(String template) {
        try {
            new XmlSqlTemplate(template).process(new HashMap<>());
            fail("expected the template to be rejected: " + template);
        } catch (BuilderException expected) {
            // rejected while building the statement, before anything is evaluated
            assertSandboxVerdict(expected, template);
        }
    }

    @Test
    public void staticReferencesAreRejected() {
        assertRejectedAtSave("<bind name='q' value=\"@java.lang.System@getenv('HOME')\"/> select #{q}");
        assertRejectedAtSave("<bind name='q' value=\"@java.lang.System@getProperty('user.dir')\"/> select #{q}");
        assertRejectedAtSave("<if test=\"@java.lang.Boolean@TRUE\">select 1</if>");
        assertRejectedAtSave("<foreach collection=\"@java.lang.System@getenv().keySet()\" item='k'>#{k}</foreach>");
        assertRejectedAtRender("<bind name='q' value=\"@java.lang.Thread@currentThread().getName()\"/> select #{q}");
    }

    @Test
    public void constructorsAreRejected() {
        assertRejectedAtSave(
                "<bind name='q' value=\"new java.io.FileInputStream('/etc/hosts').readAllBytes().length\"/> select #{q}");
        assertRejectedAtSave("<bind name='q' value=\"new java.io.File('/etc').list()[0]\"/> select #{q}");
        assertRejectedAtSave("<if test=\"new java.io.File('/etc/hosts').exists()\">select 1</if>");
    }

    @Test
    public void reflectiveAccessIsRejected() {
        assertRejectedAtSave("<if test=\"name.class.classLoader != null\">select 1</if>");
        assertRejectedAtSave("<if test=\"name['class'] != null\">select 1</if>");
        assertRejectedAtSave("<if test=\"name.getClass().forName('java.lang.Runtime') != null\">select 1</if>");
        assertRejectedAtSave("<bind name='q' value=\"name.getClass().getName()\"/> select #{q}");
    }

    /** The BuilderException the template is rejected with; fails the test when it is accepted instead. */
    private static String rejectionMessage(String template) {
        try {
            new XmlSqlTemplate(template).getParameterNames();
        } catch (BuilderException expected) {
            return expected.getMessage();
        }
        fail("expected the template to be rejected: " + template);
        return null;
    }

    @Test
    public void ifAndWhenNeedTheTestAttribute() {
        // A missing test attribute used to pass the save-time check (nothing to inspect) and only failed
        // when the expression was evaluated, as an opaque error
        for (String template : Arrays.asList(
                "<if>select 1</if>",
                "<if test=''>select 1</if>",
                "<if test='  '>select 1</if>",
                "<choose><when>select 1</when></choose>",
                "<when>select 1</when>")) {
            assertTrue(rejectionMessage(template), rejectionMessage(template).contains("test"));
        }
    }

    @Test
    public void reflectivePropertyNamesAreRejectedInEverySpelling() {
        // A Class hands out its protection domain, and through it the class loader and the code location;
        // a Thread its context class loader. The dotted and the bracketed spelling are the same property.
        assertTrue(rejectionMessage("<if test=\"name['protectionDomain'] != null\">select 1</if>")
                .contains("the reflective property \"protectionDomain\""));
        assertTrue(rejectionMessage("<if test=\"name.contextClassLoader != null\">select 1</if>")
                .contains("the reflective property \"contextClassLoader\""));
        assertTrue(rejectionMessage("<if test=\"name['contextClassLoader'] != null\">select 1</if>")
                .contains("the reflective property \"contextClassLoader\""));
        // walked in order, so the first reflective property on the path is the one named
        assertTrue(rejectionMessage("<if test=\"name.class.protectionDomain != null\">select 1</if>")
                .contains("the reflective property \"class\""));
        assertTrue(rejectionMessage("<bind name='q' value=\"name['protectionDomain']\"/> select #{q}")
                .contains("the reflective property \"protectionDomain\""));
    }

    /** The members the property restriction protects; a rejection must name every one of them. */
    private static final List<String> FORBIDDEN_MEMBERS =
            Arrays.asList("class", "classLoader", "protectionDomain", "contextClassLoader");

    /** The rejection says that it is a security verdict, quotes the access it is about, and names the blacklist. */
    private static void assertSecurityRejection(String template, String... quotedAccess) {
        String message = rejectionMessage(template);
        assertTrue(message, message.contains("rejected for security reasons"));
        for (String access : quotedAccess) {
            assertTrue("the message must quote the access '" + access + "': " + message, message.contains(access));
        }
        for (String member : FORBIDDEN_MEMBERS) {
            assertTrue("the message must name the forbidden member '" + member + "': " + message,
                    message.contains(member));
        }
    }

    @Test
    public void propertyNamesComputedAtRuntimeAreRejected() {
        // A blacklist can only check a name it can read. These are computed when the template runs, so
        // they could be "class" at that point — rejected whatever they would compute.
        assertRejectedAtSave("<if test=\"name['cla' + 'ss'] != null\">select 1</if>");
        assertRejectedAtSave("<if test=\"name[class] != null\">select 1</if>");
        assertRejectedAtSave("<if test=\"name[someVar] != null\">select 1</if>");
        assertRejectedAtSave("<if test=\"name[map.key] != null\">select 1</if>");
        assertRejectedAtSave("<if test=\"name[name.size() - 1] != null\">select 1</if>");
        // a negated number is an expression too (OGNL parses it as a negation), not a literal
        assertRejectedAtSave("<if test=\"name[-1] != null\">select 1</if>");
        // the same rule wherever an expression can sit
        assertRejectedAtSave("<bind name='q' value=\"name[someVar]\"/> select #{q}");
        assertRejectedAtSave("<foreach collection=\"rows[idx]\" item='r'>#{r}</foreach>");
        assertRejectedAtSave("select ${row[col]}");
    }

    @Test
    public void propertyRejectionsReadAsSecurityErrors() {
        // what the verdict is, what it points at, and what it protects
        assertSecurityRejection("<if test=\"name['cla' + 'ss'] != null\">select 1</if>",
                "name[(\"cla\" + \"ss\")]");
        assertSecurityRejection("<if test=\"name[someVar] != null\">select 1</if>", "name[someVar]");
        // the constant name gets the same kind of message
        assertSecurityRejection("<if test=\"name['class'] != null\">select 1</if>", "name[\"class\"]");
        assertSecurityRejection("<if test=\"name.classLoader != null\">select 1</if>", "name.classLoader");
    }

    @Test
    public void literalPropertyNamesStillWork() {
        // what is left of bracket access: a literal key, checked against the blacklist like a dotted name
        String template = "select * from t <where>"
                + "<if test=\"row['name'] != null and row.name != ''\">and a = #{row.name}</if>"
                + "<if test=\"ids[0] == 1\">and b = #{ids[0]}</if>"
                + "<if test=\"user.name != null\">and c = #{user.name}</if>"
                + "</where>";
        Map<String, Object> row = new HashMap<>();
        row.put("name", "abc");
        Map<String, Object> user = new HashMap<>();
        user.put("name", "u");
        Map<String, Object> params = new HashMap<>();
        params.put("row", row);
        params.put("ids", Arrays.asList(1L, 2L));
        params.put("user", user);

        SqlMeta meta = new XmlSqlTemplate(template).process(params);
        assertTrue(meta.getSql(), meta.getSql().contains("a = ?"));
        assertTrue(meta.getSql(), meta.getSql().contains("b = ?"));
        assertTrue(meta.getSql(), meta.getSql().contains("c = ?"));
        assertEquals(Arrays.asList("abc", 1L, "u"), meta.getParameter());
    }

    @Test
    public void sqlPlaceholdersAreNotSubjectToThePropertyRule() {
        // the rule is about OGNL expressions. #{} is bound by name, and ${} is checked only as one
        String template = "select * from t where id = #{id} and n = #{ids[0]} and m = #{rows[0].id}"
                + " and c = #{row.col} order by ${order}, ${row['dir']}";
        XmlSqlTemplate xml = new XmlSqlTemplate(template);
        assertTrue(xml.getParameterNames().keySet()
                .containsAll(Arrays.asList("id", "ids", "rows", "row", "order")));

        Map<String, Object> row = new HashMap<>();
        row.put("col", "x");
        row.put("dir", "desc");
        Map<String, Object> line = new HashMap<>();
        line.put("id", 7);
        Map<String, Object> params = new HashMap<>();
        params.put("id", 1);
        params.put("ids", Arrays.asList(10, 20));
        params.put("rows", Collections.singletonList(line));
        params.put("row", row);
        params.put("order", "id");

        SqlMeta meta = xml.process(params);
        assertTrue(meta.getSql(), meta.getSql().endsWith("order by id, desc"));
        assertEquals(Arrays.asList(1, 10, 7, "x"), meta.getParameter());
    }

    @Test
    public void evalIsRejected() {
        assertRejectedAtSave("<bind name='q' value=\"('1' + '+1')(#this)\"/> select #{q}");
    }

    @Test
    public void dollarTokensFollowTheSamePolicy() {
        assertRejectedAtSave("select ${@java.lang.System@getenv('HOME')}");
        assertRejectedAtSave("select ${name.getClass().getName()}");
    }

    /**
     * The loop variable nested in an {@code <if>} inside the foreach body is the loop variable all the same:
     * it is folded into the collection like one written directly in the body. It used to be registered under
     * its own name, so "parse parameters" reported a top-level {@code id} that does not exist at run time.
     */
    @Test
    public void loopVariableNestedInAnIfFoldsIntoTheCollection() {
        String template = "select * from t <where>"
                + "<if test=\"ids != null and ids.size() > 0\">"
                + "<foreach collection='ids' item='id' open='and id in (' separator=',' close=')'>"
                + "<choose><when test='id != null'>#{id}, #{id.name}</when><otherwise>#{other}</otherwise></choose>"
                + "</foreach></if></where> and flag = #{flag}";
        Map<String, Boolean> names = new XmlSqlTemplate(template).getParameterNames();
        assertFalse("no top-level loop variable: " + names, names.containsKey("id"));
        assertFalse(names.containsKey("id.name"));
        assertTrue(names.keySet().containsAll(Arrays.asList("ids", "flag", "other", "ids.name")));
        assertEquals(Boolean.TRUE, names.get("ids"));
        assertEquals(Boolean.FALSE, names.get("ids.name"));
        assertEquals(Boolean.FALSE, names.get("other"));
    }

    @Test
    public void everyDayExpressionsStillWork() {
        String template = "select * from t <where>"
                + "<if test=\"name != null and name != ''\">and name like #{name}</if>"
                + "<if test=\"type == 1 or type == 2\">and type = #{type}</if>"
                + "<if test=\"email != null and email.contains(&quot;@&quot;)\">and email = #{email}</if>"
                + "<if test=\"ids != null and ids.size() > 0\">"
                + "<foreach collection='ids' item='id' open='and id in (' separator=',' close=')'>#{id}</foreach>"
                + "</if>"
                + "</where> order by ${order}";
        XmlSqlTemplate xml = new XmlSqlTemplate(template);
        assertTrue(xml.getParameterNames().keySet()
                .containsAll(Arrays.asList("name", "type", "email", "ids", "order")));

        Map<String, Object> params = new HashMap<>();
        params.put("name", "abc");
        params.put("type", 1);
        params.put("email", "someone@example.com");
        params.put("ids", Arrays.asList(1L, 2L));
        params.put("order", "id desc");
        SqlMeta meta = xml.process(params);

        assertTrue(meta.getSql(), meta.getSql().contains("name like ?"));
        assertTrue(meta.getSql(), meta.getSql().contains("and type = ?"));
        assertTrue(meta.getSql(), meta.getSql().contains("and id in ("));
        assertTrue(meta.getSql(), meta.getSql().contains("order by id desc"));
        assertEquals(Arrays.asList("abc", 1, "someone@example.com", 1L, 2L), meta.getParameter());
    }

    @Test
    public void bindWithLiteralArithmeticStillWorks() {
        String template = "<bind name=\"pattern\" value=\"'%' + keyword + '%'\"/>select * from t where name like #{pattern}";
        SqlMeta meta = new XmlSqlTemplate(template).process(Collections.singletonMap("keyword", "abc"));

        assertEquals(Arrays.asList("%abc%"), meta.getParameter());
    }
}
