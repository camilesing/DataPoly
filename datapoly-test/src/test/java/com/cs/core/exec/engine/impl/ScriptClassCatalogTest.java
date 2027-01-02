// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.testing.HutoolSpringStub;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The editor's class catalog (C1): the allowed packages' public classes from the runtime image, the members
 * of one of them by reflection with the refused names left out, the sandbox's three lists as the only
 * criteria, and the host's extra classes.
 */
public class ScriptClassCatalogTest {

    private static List<String> names(List<ScriptClassCatalog.ClassEntry> entries) {
        List<String> names = new ArrayList<>();
        for (ScriptClassCatalog.ClassEntry entry : entries) {
            names.add(entry.getName());
        }
        return names;
    }

    private static List<String> memberNames(List<ScriptClassCatalog.MemberEntry> entries) {
        List<String> names = new ArrayList<>();
        for (ScriptClassCatalog.MemberEntry member : entries) {
            names.add(member.getName());
        }
        return names;
    }

    @Test
    public void anAllowedPackageListsItsPublicTopLevelClassesOnce() {
        List<ScriptClassCatalog.ClassEntry> math = ScriptClassCatalog.classesIn("java.math");
        Assert.assertTrue(names(math).toString(), names(math).contains("BigDecimal"));
        Assert.assertTrue(names(math).toString(), names(math).contains("RoundingMode"));
        // sorted, no nested class (Outer$Inner), and the same list on the second ask
        List<String> sorted = new ArrayList<>(names(math));
        java.util.Collections.sort(sorted);
        Assert.assertEquals(sorted, names(math));
        for (String name : names(math)) {
            Assert.assertFalse(name, name.contains("$") || name.contains("."));
        }
        Assert.assertSame("cached per package", math, ScriptClassCatalog.classesIn("java.math"));
        // java.lang has String and Math, and not the denied System / Runtime / ProcessBuilder / Class
        List<String> lang = names(ScriptClassCatalog.classesIn("java.lang"));
        Assert.assertTrue(lang.contains("String") && lang.contains("Math") && lang.contains("StringBuilder"));
        for (String denied : new String[]{"System", "Runtime", "ProcessBuilder", "Process", "Class", "ClassLoader", "Thread", "ThreadLocal"}) {
            Assert.assertFalse(denied, lang.contains(denied));
        }
        // java.util has ArrayList and not ServiceLoader / Timer / Formatter
        List<String> util = names(ScriptClassCatalog.classesIn("java.util"));
        Assert.assertTrue(util.contains("ArrayList") && util.contains("HashMap") && util.contains("Optional"));
        Assert.assertFalse(util.contains("ServiceLoader"));
        Assert.assertFalse(util.contains("Timer"));
        // groovy.lang without the meta protocol
        List<String> groovy = names(ScriptClassCatalog.classesIn("groovy.lang"));
        Assert.assertTrue(groovy.contains("Closure"));
        Assert.assertFalse(groovy.contains("GroovyShell") || groovy.contains("MetaClass") || groovy.contains("Binding"));
    }

    @Test
    public void aPackageOutsideTheAllowlistIsRefused() {
        for (String pkg : new String[]{"java.io", "java.net", "java.sql", "org.springframework", "java.util.concurrent", "", null}) {
            try {
                ScriptClassCatalog.classesIn(pkg);
                Assert.fail("must be refused: [" + pkg + "]");
            } catch (CommonException e) {
                Assert.assertEquals("[" + pkg + "]", ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
    }

    @Test
    public void membersOfAClassAreItsPublicOnesWithoutTheRefusedNames() {
        ScriptClassCatalog.ClassDoc bigDecimal = ScriptClassCatalog.membersOf("BigDecimal");
        Assert.assertEquals("java.math.BigDecimal", bigDecimal.getFullName());
        List<String> methods = memberNames(bigDecimal.getMethods());
        Assert.assertTrue(methods.toString(), methods.contains("add") && methods.contains("valueOf") && methods.contains("setScale"));
        Assert.assertFalse("getClass is left out, it is refused by name", methods.contains("getClass"));
        Assert.assertFalse("the meta protocol names are left out", methods.contains("getProperty") || methods.contains("invokeMethod"));
        // static and instance are told apart; the signature carries the parameters and the return type
        ScriptClassCatalog.MemberEntry valueOf = bigDecimal.getMethods().stream().filter(m -> m.getName().equals("valueOf")).findFirst().get();
        Assert.assertTrue(valueOf.isStaticMember());
        Assert.assertTrue(valueOf.getSignature(), valueOf.getSignature().startsWith("valueOf(") && valueOf.getSignature().endsWith("-> BigDecimal"));
        // an allowed-package type reads simple in a signature, another one in full
        ScriptClassCatalog.MemberEntry longValue = bigDecimal.getMethods().stream().filter(m -> m.getName().equals("longValue")).findFirst().get();
        Assert.assertEquals("longValue() -> long", longValue.getSignature());
        Assert.assertEquals("static method", valueOf.getKind());
        // a constructor each
        Assert.assertFalse(bigDecimal.getConstructors().isEmpty());
        Assert.assertEquals("constructor", bigDecimal.getConstructors().get(0).getKind());
        // by full name too, and the simple name resolves the same class
        Assert.assertSame(bigDecimal.getClass(), ScriptClassCatalog.membersOf("java.math.BigDecimal").getClass());
        // Math: a static method, and a field
        ScriptClassCatalog.ClassDoc math = ScriptClassCatalog.membersOf("Math");
        Assert.assertTrue(memberNames(math.getMethods()).contains("abs"));
        Assert.assertTrue(memberNames(math.getFields()).contains("PI"));
        // the refused members of String: getClass is gone, the rest stays
        ScriptClassCatalog.ClassDoc string = ScriptClassCatalog.membersOf("String");
        Assert.assertTrue(memberNames(string.getMethods()).contains("length"));
        Assert.assertFalse(memberNames(string.getMethods()).contains("getClass"));
    }

    @Test
    public void aDeniedOrUnknownClassIsRefusedUnlessTheHostVouchesForIt() {
        for (String name : new String[]{"java.lang.Runtime", "java.lang.System", "groovy.lang.GroovyShell", "java.io.File"}) {
            try {
                ScriptClassCatalog.membersOf(name);
                Assert.fail("must be refused: " + name);
            } catch (CommonException e) {
                Assert.assertEquals(name, ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
        for (String name : new String[]{"No.Such.Class", "NoSuchClass", "", null, "Outer$Inner"}) {
            try {
                ScriptClassCatalog.membersOf(name);
                Assert.fail("must be refused: " + name);
            } catch (CommonException e) {
                Assert.assertEquals(String.valueOf(name), ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
        // the host's additions: listed in their package and their members shown, whatever the sandbox says
        try (HutoolSpringStub.Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(java.util.Collections.singletonMap(
                ScriptClassCatalog.KEY_EXTRA_CLASSES, "java.io.File, java.lang.Runtime, com.example.Host")))) {
            ScriptClassCatalog.PACKAGES.clear();
            List<String> io = names(ScriptClassCatalog.classesIn("java.io"));
            Assert.fail("java.io is not an allowed package, extras or not");
        } catch (CommonException expected) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, expected.getCode());
        }
        try (HutoolSpringStub.Registration ignored = HutoolSpringStub.install(HutoolSpringStub.environment(java.util.Collections.singletonMap(
                ScriptClassCatalog.KEY_EXTRA_CLASSES, "java.lang.Runtime")))) {
            ScriptClassCatalog.ClassDoc runtime = ScriptClassCatalog.membersOf("java.lang.Runtime");
            Assert.assertEquals("java.lang.Runtime", runtime.getFullName());
            Assert.assertTrue("the refused names are left out even here", !memberNames(runtime.getMethods()).contains("getClass"));
            // and a denied class without the host's word is still refused
            try {
                ScriptClassCatalog.membersOf("java.lang.System");
                Assert.fail();
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        } finally {
            ScriptClassCatalog.PACKAGES.clear();
        }
    }
}
