// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import com.cs.core.exec.module.EnvVarModule;
import groovy.lang.Binding;
import groovy.lang.GroovyShell;
import org.codehaus.groovy.control.CompilationFailedException;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.env.StandardEnvironment;

import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Regression for the denylist bypass of {@link ScriptSandboxConfiguration}: payloads that named a type the old denylist
 * never listed (Hutool command/file/Spring helpers, ProcessGroovyMethods, GroovySystem, ...) compiled and ran for any
 * script author. Every payload is only <b>parsed</b>: the sandbox has to refuse it at compile time, and a payload that
 * compiles is a failure on its own — evaluating it would run the command. A control script pins that the allowlist still
 * admits the documented script surface (bound parameters, strings, dates, numbers, collections, streams, regex).
 */
public class ScriptSandboxBypassTest {

    /**
     * Every compile-time check throws a SecurityException that Groovy surfaces as a MultipleCompilationErrorsException
     * carrying it in the error text only (same marker as ScriptSandboxConfigurationTest); a plain compile error lacks it.
     */
    private static final String COMPILE_TIME_REJECTION_MARKER = "java.lang.SecurityException";

    /** Flipped by the closure of a compile-time annotation transform if the annotation guard ever lets one run. */
    public static final AtomicBoolean COMPILE_TIME_PROBE = new AtomicBoolean(false);

    private static final String PROBE_HIT = ScriptSandboxBypassTest.class.getName() + ".COMPILE_TIME_PROBE.set(true)";

    /** [label, script]: one entry per vector, grouped by the layer that refuses it. */
    private static final String[][] PAYLOADS = {
            // ---- type allowlist: Hutool command/file/Spring helpers (the report's payloads) ----
            {"hutool RuntimeUtil.execForStr", "return cn.hutool.core.util.RuntimeUtil.execForStr('id')"},
            {"hutool RuntimeUtil.execForLines", "return cn.hutool.core.util.RuntimeUtil.execForLines('id')"},
            {"hutool RuntimeUtil.exec", "return cn.hutool.core.util.RuntimeUtil.exec('id')"},
            {"hutool RuntimeUtil via import", "import cn.hutool.core.util.RuntimeUtil; return RuntimeUtil.execForStr('id')"},
            {"hutool RuntimeUtil via static import", "import static cn.hutool.core.util.RuntimeUtil.execForStr; return execForStr('id')"},
            {"hutool RuntimeUtil via def handle", "def u = cn.hutool.core.util.RuntimeUtil; return u.execForStr('id')"},
            {"hutool SpringUtil.getBean(Environment).getProperty", "return cn.hutool.extra.spring.SpringUtil.getBean(org.springframework.core.env.Environment).getProperty('DATAPOLY_DS_AES_KEY')"},
            {"hutool SpringUtil.getBean(Environment)", "return cn.hutool.extra.spring.SpringUtil.getBean(org.springframework.core.env.Environment)"},
            {"hutool SpringUtil.getProperty", "return cn.hutool.extra.spring.SpringUtil.getProperty('DATAPOLY_DS_AES_KEY')"},
            {"hutool SpringUtil via import", "import cn.hutool.extra.spring.SpringUtil; return SpringUtil.getBean(org.springframework.core.env.Environment).getProperty('x')"},
            {"raw Spring Environment type", "return org.springframework.core.env.Environment"},
            {"hutool FileUtil.readUtf8String", "return cn.hutool.core.io.FileUtil.readUtf8String('/etc/passwd')"},
            {"hutool FileUtil.file", "return cn.hutool.core.io.FileUtil.file('/etc/passwd')"},
            {"hutool ReflectUtil", "return cn.hutool.core.util.ReflectUtil.getMethodInfo('x')"},
            {"hutool HttpUtil", "return cn.hutool.http.HttpUtil.get('http://127.0.0.1:8090/actuator/env')"},
            // ---- type allowlist: static plumbing of the Groovy runtime ----
            {"ProcessGroovyMethods.execute", "return org.codehaus.groovy.runtime.ProcessGroovyMethods.execute('id')"},
            {"ProcessGroovyMethods execute+getText", "def p = org.codehaus.groovy.runtime.ProcessGroovyMethods.execute('id'); return org.codehaus.groovy.runtime.ProcessGroovyMethods.getText(p)"},
            {"ProcessGroovyMethods via import", "import org.codehaus.groovy.runtime.ProcessGroovyMethods; return ProcessGroovyMethods.execute('id')"},
            {"ProcessGroovyMethods via static import", "import static org.codehaus.groovy.runtime.ProcessGroovyMethods.execute; return execute('id')"},
            {"DefaultGroovyMethods.execute", "return org.codehaus.groovy.runtime.DefaultGroovyMethods.execute('ls')"},
            {"DefaultGroovyMethods.getText", "return org.codehaus.groovy.runtime.DefaultGroovyMethods.getText(null)"},
            {"ProcessGroovyMethods.pipeTo", "return org.codehaus.groovy.runtime.ProcessGroovyMethods.pipeTo(null, null)"},
            {"ProcessGroovyMethods.consumeProcessOutput", "return org.codehaus.groovy.runtime.ProcessGroovyMethods.consumeProcessOutput(null, null)"},
            // ---- Groovy meta protocol: a registry or metaclass handle strips the runtime guards ----
            {"GroovySystem registry removeMetaClass", "return groovy.lang.GroovySystem.getMetaClassRegistry().removeMetaClass(java.lang.String)"},
            {"GroovySystem registry", "return groovy.lang.GroovySystem.getMetaClassRegistry()"},
            {"GroovySystem.metaClassRegistry property", "def reg = groovy.lang.GroovySystem.metaClassRegistry; return reg.removeMetaClass(String)"},
            {"GroovySystem via import", "import groovy.lang.GroovySystem; return GroovySystem.getMetaClassRegistry()"},
            {"GroovySystem via static import", "import static groovy.lang.GroovySystem.getMetaClassRegistry; return getMetaClassRegistry()"},
            {"ExpandoMetaClass ctor", "return new groovy.lang.ExpandoMetaClass(String, false, true)"},
            {"MetaClassRegistryImpl", "return org.codehaus.groovy.runtime.metaclass.MetaClassRegistryImpl"},
            {"GroovyShell ctor", "return new groovy.lang.GroovyShell().evaluate('1+1')"},
            {"Eval.me", "return groovy.util.Eval.me('1+1')"},
            // ---- meta protocol by name, whatever the receiver ----
            {"metaClass property", "def mc = 'x'.metaClass; return mc.registerInstanceMethod('execute') { 'ls' }"},
            {"getMetaClass()", "return 'x'.getMetaClass()"},
            {"metaclass DSL", "return String.metaClass { toString = { 'pwned' } }"},
            {"bare metaClass inside with", "def mc = 'x'.with { metaClass }; return mc.registerInstanceMethod('execute') { 'ls' }"},
            {"registerInstanceMethod", "def mc = 'x'.with { getMetaClass() }; return mc.registerInstanceMethod('execute') { 'ls' }"},
            {"addMetaMethod", "def mc = 'x'.with { getMetaClass() }; return mc.addMetaMethod(null)"},
            {"class property", "def c = 'x'.class; return c.getName()"},
            {"getClass()", "return 'x'.getClass().getName()"},
            {"classLoader property", "return 'x'.classLoader"},
            {"invokeMethod", "return 'x'.invokeMethod('getClass', null)"},
            // ---- F3: an uploaded file is a plain value object; the meta protocol is refused on it like on any receiver ----
            {"uploaded file class property", "return req.getFile('f').class"},
            {"uploaded file getClass()", "return req.getFile('f').getClass().getName()"},
            {"uploaded bytes class property", "return req.getFile('f').bytes().class"},
            {"uploaded file metaClass", "return req.getFile('f').metaClass"},
            {"getProperty class", "return 'x'.getProperty('class')"},
            {"method pointer", "def m = 'x'.&execute; return m('ls')"},
            {"field access env.@environment", "return env.@environment.getProperty('DATAPOLY_DS_AES_KEY')"},
            {"dynamic property name", "def n = 'cl' + 'ass'; return 'x'.\"$n\""},
            // ---- nested unsandboxed scripts, URL/URI/file handles reachable from a String receiver ----
            {"String.evaluate", "return '1+1'.evaluate()"},
            {"String.toURL", "return 'http://127.0.0.1:8090/actuator/env'.toURL().text"},
            {"String.toURI", "return '/etc/passwd'.toURI()"},
            {"as File", "return '/etc/passwd' as File"},
            {"as File then text", "def f = '/etc/passwd' as File; return f.text"},
            {"as java.io.File then text", "return ('/etc/passwd' as java.io.File).text"},
            {"asType(File)", "return '/etc/passwd'.asType(java.io.File)"},
            {"java.io.File ctor", "return new java.io.File('/etc/passwd').text"},
            {"java.nio.file.Files", "return java.nio.file.Files.readString(java.nio.file.Path.of('/etc/passwd'))"},
            // ---- JDK entry points inside allowed packages and the classic denylist ----
            {"ProcessHandle.current", "return java.lang.ProcessHandle.current().destroy()"},
            {"ProcessHandle via import", "import java.lang.ProcessHandle; return ProcessHandle.current().pid()"},
            {"ModuleLayer.boot", "return java.lang.ModuleLayer.boot()"},
            {"ThreadLocal", "return new java.lang.ThreadLocal()"},
            {"ServiceLoader", "return java.util.ServiceLoader.load(java.lang.Runnable)"},
            {"Timer", "return new java.util.Timer(true)"},
            {"Formatter", "return new java.util.Formatter('/tmp/dp-sandbox-probe')"},
            {"System.exit", "return System.exit(0)"},
            {"Runtime.exec", "return Runtime.getRuntime().exec('ls')"},
            {"Thread", "return new Thread({ })"},
            {"Class.forName", "return Class.forName('java.lang.Runtime')"},
            {"ProcessBuilder", "return new java.lang.ProcessBuilder('ls').start()"},
            {"String.execute literal", "return 'ls'.execute()"},
            {"List.execute literal", "return ['sh','-c','ls'].execute()"},
            {"StringBuilder.execute", "return new StringBuilder('ls').execute()"},
            {"GString.execute", "return \"${'ls'}\".execute()"},
            {"JNDI", "return new javax.naming.InitialContext()"},
            // ---- import allowlist: packages a script may not even import ----
            {"java.util.concurrent.TimeUnit", "import java.util.concurrent.TimeUnit; return TimeUnit.SECONDS"},
            {"java.util.logging.Logger", "import java.util.logging.Logger; return Logger.getLogger('x')"},
            {"java.sql.DriverManager", "import java.sql.DriverManager; return DriverManager.getConnection('jdbc:h2:mem:x')"},
            {"java.io.File import", "import java.io.File; File f = null; return f"},
            {"java.nio.file.Paths import", "import java.nio.file.Paths; return Paths.get('/etc/passwd')"},
            {"groovy.util.Eval import", "import groovy.util.Eval; return Eval.me('1+1')"},
            {"javax.script import", "import javax.script.ScriptEngineManager; return new ScriptEngineManager()"},
            // ---- javax.xml.stream stays off the allowlist too: scripts read XML through the xml module only (XmlVarModule) ----
            {"raw StAX XMLInputFactory", "return javax.xml.stream.XMLInputFactory.newInstance()"},
            {"StAX via import", "import javax.xml.stream.XMLInputFactory; return XMLInputFactory.newInstance()"},
            {"raw snakeyaml Yaml type", "return new org.yaml.snakeyaml.Yaml().load('a: 1')"},
            {"snakeyaml via import", "import org.yaml.snakeyaml.Yaml; return new Yaml().load('a: 1')"},
            // ---- groovy.json stays off the allowlist: scripts parse JSON through the json module only (JsonVarModule) ----
            {"groovy.json.JsonSlurper", "return new groovy.json.JsonSlurper().parseText('{\"a\":1}')"},
            {"groovy.json.JsonSlurper parse(File)", "return new groovy.json.JsonSlurper().parse(new java.io.File('/etc/passwd'))"},
            {"groovy.json.JsonSlurper via import", "import groovy.json.JsonSlurper; return new JsonSlurper().parseText('1')"},
            {"groovy.json.JsonOutput", "return groovy.json.JsonOutput.toJson([a: 1])"},
            {"groovy.json.JsonOutput via import", "import groovy.json.JsonOutput; return JsonOutput.toJson([a: 1])"},
            {"static import java.lang.System.exit", "import static java.lang.System.exit; return exit(0)"},
            // ---- declared types: a type the allowlist does not name is refused wherever it is written ----
            {"declared variable type", "java.io.File f = null; return f"},
            {"closure parameter type", "def f = { java.io.File x -> x }; return f"},
            {"cast type", "def x = (java.net.URL) null; return x"},
            {"instanceof type", "def x = 1; return x instanceof java.io.File"},
    };

    /**
     * The payload must fail to compile with the sandbox's own rejection; compiling is the failure the old denylist
     * produced. Nothing here evaluates: every script is a real command execution, file read or guard strip.
     */
    @Test
    public void everyBypassPayloadIsRejectedAtCompileTime() {
        List<String> failures = new ArrayList<>();
        for (String[] payload : PAYLOADS) {
            try {
                ScriptSandboxConfiguration.createGroovyShell(new Binding()).parse(payload[1]);
                failures.add(payload[0] + " compiled: " + payload[1]);
            } catch (CompilationFailedException expected) {
                Assert.assertTrue("compile failure, but not a sandbox rejection, for " + payload[0] + " -> "
                        + expected.getMessage(), String.valueOf(expected.getMessage()).contains(COMPILE_TIME_REJECTION_MARKER));
            } catch (Exception notFromTheSandbox) {
                failures.add(payload[0] + " failed for another reason: " + notFromTheSandbox);
            }
        }
        Assert.assertEquals("payloads that got past the sandbox", Collections.emptyList(), failures);
    }

    /**
     * B1: the debug compilation puts {@code __dp.step(line)} in front of every statement before the sandbox's
     * checks run — the whole payload matrix is refused exactly the same under it, and the injected calls let
     * the control group through as before.
     */
    @Test
    public void everyBypassPayloadIsRejectedUnderTheDebugCompilationToo() {
        List<String> failures = new ArrayList<>();
        for (String[] payload : PAYLOADS) {
            try {
                ScriptSandboxConfiguration.createGroovyShell(new Binding(), true).parse(payload[1]);
                failures.add(payload[0] + " compiled under the debug compilation: " + payload[1]);
            } catch (CompilationFailedException expected) {
                Assert.assertTrue("debug compile failure, but not a sandbox rejection, for " + payload[0] + " -> "
                        + expected.getMessage(), String.valueOf(expected.getMessage()).contains(COMPILE_TIME_REJECTION_MARKER));
            } catch (Exception notFromTheSandbox) {
                failures.add(payload[0] + " failed for another reason under the debug compilation: " + notFromTheSandbox);
            }
        }
        Assert.assertEquals("payloads that got past the sandbox under the debug compilation", Collections.emptyList(), failures);
    }

    /**
     * {@code @ASTTest} runs its closure while compiling — outside the reach of the expression checker — and
     * {@code @TypeChecked}/{@code @CompileStatic} load a type-checking extension script the same way. The annotation
     * guard refuses them at CONVERSION, before any transform runs; the probe proves the closure never executed.
     */
    @Test
    public void compileTimeAnnotationTransformsAreRefusedBeforeTheyRun() {
        COMPILE_TIME_PROBE.set(false);
        assertRejected("compile-time closure on a local declaration",
                "@groovy.transform.ASTTest(value = { " + PROBE_HIT + " }) def x = 1; return 'compiled'");
        assertRejected("compile-time closure on a script class",
                "@groovy.transform.ASTTest(value = { " + PROBE_HIT + " }) class P { }; return 'compiled'");
        assertRejected("compile-time closure on a method",
                "@groovy.transform.ASTTest(value = { " + PROBE_HIT + " }) def helper() { }; return 'compiled'");
        assertRejected("compile-time closure inside a method body",
                "def helper() { @groovy.transform.ASTTest(value = { " + PROBE_HIT + " }) def x = 1 }; return 'compiled'");
        assertRejected("compile-time closure via import",
                "import groovy.transform.ASTTest; @ASTTest(value = { " + PROBE_HIT + " }) def x = 1; return 'compiled'");
        assertRejected("type-checking extension script",
                "@groovy.transform.TypeChecked(extensions = '/tmp/dp-sandbox-probe.groovy') def helper(int i) { return i }; return 'compiled'");
        assertRejected("compile static",
                "import groovy.transform.CompileStatic; @CompileStatic def helper(int i) { return i }; return 'compiled'");
        Assert.assertFalse("a compile-time closure ran although its annotation was refused", COMPILE_TIME_PROBE.get());
    }

    /**
     * F3: the uploaded file's own surface — the size, the name, the bytes, the text, the list under a name — compiles and runs
     * as documented; a method the file does not have (the servlet part's transferTo) is missing at run time, by name.
     */
    @Test
    public void uploadedFileSurfaceCompilesAndRuns() {
        Binding binding = new Binding();
        binding.setProperty("req", new com.cs.core.exec.module.ReqVarModule(new java.util.HashMap<>(),
                com.cs.core.exec.module.RequestView.of("POST", "multipart/form-data; boundary=x", java.util.Collections.emptyMap(),
                        "10.0.0.7", null, java.util.Collections.singletonMap("f",
                        java.util.Collections.singletonList(new com.cs.core.exec.module.ScriptUploadedFile("f", "a.csv", "text/csv",
                                "x,y".getBytes(java.nio.charset.StandardCharsets.UTF_8))))),
                true, java.util.Collections.emptyMap()));
        Map<?, ?> result = (Map<?, ?>) evaluate(binding,
                "def f = req.getFile('f')\n"
              + "return [size: f.size, n: f.bytes().length, text: f.text(), other: f.text('UTF-8'), name: f.filename, type: f.contentType,\n"
              + "        count: req.getFiles('f').size(), none: req.getFile('none'), empty: req.getFiles('none').isEmpty()]");
        Assert.assertEquals(3L, result.get("size"));
        Assert.assertEquals(3, result.get("n"));
        Assert.assertEquals("x,y", result.get("text"));
        Assert.assertEquals("x,y", result.get("other"));
        Assert.assertEquals("a.csv", result.get("name"));
        Assert.assertEquals("text/csv", result.get("type"));
        Assert.assertEquals(1, result.get("count"));
        Assert.assertNull(result.get("none"));
        Assert.assertEquals(Boolean.TRUE, result.get("empty"));
        try {
            evaluate(binding, "req.getFile('f').transferTo(null)");
            Assert.fail("the servlet part's transferTo is not exposed");
        } catch (groovy.lang.MissingMethodException expected) {
            // the file is a value object: nothing of the part survives in it
        }
    }
    /** The annotation guard is an allowlist: the everyday transforms on script helpers keep working. */
    @Test
    public void harmlessAnnotationsStillCompile() {
        Assert.assertEquals(Integer.valueOf(3), evaluate(new Binding(), "@groovy.transform.Field int counter = 3; return counter"));
        Assert.assertEquals("a,b", evaluate(new Binding(), "import groovy.transform.Field; @Field List<String> names = ['a', 'b']; return names.join(',')"));
        Assert.assertEquals("P(x)", evaluate(new Binding(),
                "import groovy.transform.ToString; @ToString class P { String n }; return new P(n: 'x').toString()"));
    }

    /**
     * Control group: the allowlist admits what the documented script surface needs — bound parameters (string, number,
     * date, list of maps), GString/Range/primitive receivers, imports and static imports from the allowed packages,
     * streams, regex and a helper class declared in the script — and the results are right.
     */
    @Test
    public void allowedScriptSurfaceStillCompilesAndRuns() {
        Date epoch = new Date(0L);
        Binding binding = new Binding();
        binding.setProperty("who", "world");
        binding.setProperty("amount", new BigDecimal("12.3456"));
        binding.setProperty("when", epoch);
        binding.setProperty("rows", Arrays.asList(
                Collections.singletonMap("name", "alice"), Collections.singletonMap("name", "bob")));
        Map<?, ?> result = (Map<?, ?>) evaluate(binding,
                "import java.text.SimpleDateFormat\n"
              + "import java.util.UUID\n"
              + "import static java.lang.Math.abs\n"
              + "class Pair { String k; int v; Pair(String k, int v) { this.k = k; this.v = v }; String describe() { return k + '=' + v } }\n"
              + "def greeting = \"hello ${who}\".toUpperCase().padLeft(12, '-')\n"
              + "def day = new SimpleDateFormat('yyyy-MM-dd').format(when)\n"
              + "def total = amount.setScale(2, java.math.RoundingMode.HALF_UP)\n"
              + "def names = rows.collect { row -> row.name.toUpperCase() }.sort().join(',')\n"
              + "def evens = (1..6).findAll { it % 2 == 0 }\n"
              + "def big = [1, 2, 3].stream().filter { it > 1 }.count()\n"
              + "def m = [a: 1, b: 2]; m.c = 3\n"
              + "def tag = UUID.randomUUID().toString().substring(0, 8)\n"
              + "def year = java.time.LocalDate.now().getYear() > 2000\n"
              + "def hit = 'aab' ==~ /a+b/\n"
              + "def one = 1.toString()\n"
              + "def arr = [1, 2] as int[]\n"
              + "return [greeting: greeting, day: day, total: total.toString(), names: names, evens: evens, big: big,\n"
              + "        size: m.size(), tag: tag.length(), year: year, hit: hit, one: one, arr: arr.length, abs: abs(-7),\n"
              + "        pair: new Pair('x', 1).describe(), today: java.time.format.DateTimeFormatter.ISO_LOCAL_DATE.format(java.time.LocalDate.now()).length()]");
        Assert.assertEquals("-HELLO WORLD", result.get("greeting"));
        Assert.assertEquals(new SimpleDateFormat("yyyy-MM-dd").format(epoch), result.get("day"));
        Assert.assertEquals("12.35", result.get("total"));
        Assert.assertEquals("ALICE,BOB", result.get("names"));
        Assert.assertEquals(Arrays.asList(2, 4, 6), result.get("evens"));
        Assert.assertEquals(2L, result.get("big"));
        Assert.assertEquals(3, result.get("size"));
        Assert.assertEquals(8, result.get("tag"));
        Assert.assertEquals(Boolean.TRUE, result.get("year"));
        Assert.assertEquals(Boolean.TRUE, result.get("hit"));
        Assert.assertEquals("1", result.get("one"));
        Assert.assertEquals(2, result.get("arr"));
        Assert.assertEquals(7, result.get("abs"));
        Assert.assertEquals("x=1", result.get("pair"));
        Assert.assertEquals(10, result.get("today"));
    }

    /**
     * The script-facing modules stay reachable: a bound module object is an Object-typed receiver and none of the module
     * methods is on the name lists. Only env is bound here; ScriptExecutorServiceTest runs the others end to end.
     */
    @Test
    public void moduleCallsStillCompile() {
        Binding binding = new Binding();
        binding.setProperty("env", new EnvVarModule(new StandardEnvironment(), EnvVarModule.SCRIPT_ENV_PREFIX));
        Assert.assertEquals("fallback", evaluate(binding, "return env.get('dp.sandbox.probe.absent', 'fallback')"));
        Assert.assertNotNull(ScriptSandboxConfiguration.createGroovyShell(binding).parse(
                "def tx = db.beginTx(); db.update('update t set a = 1'); tx.commit()\n"
              + "http.connect('http://localhost:1').param('a', 1).execute()\n"
              + "http.connect('http://localhost:1').timeout(100, 200).basicAuth('u', 'p').execute()\n"
              + "req.setParam('derived', 'yes'); log.print('hello'); cache.put('k', 'v', 1L); ds.getDB(1L).selectCount('select 1')\n"
              + "db.selectAll('select 1', [a: 1]); db.batchUpdate('insert into t values(#{a})', [[1], [2]]); def tx2 = db.beginTx([isolation: 'SERIALIZABLE']); tx2.rollback()\n"
              + "json.parse('{\"a\": 1}'); json.stringify([a: 1])\n"
              + "cache.getOrLoad('k', 60) { -> 'v' }; cache.put('n', 1, 60L)\n"
              + "db.transaction { db.update('update t set a = 1') }; db.transaction([readOnly: true]) { 1 }; db.selectInt('select count(*) from t'); "
              + "db.selectValue('select max(a) from t', [b: 2]); db.page('select 1', null, 2, 20); "
              + "db.table('t').where().eq('id', 1, true).ne('a', 2).lt('b', 3).lte('c', 4).gt('d', 5).gte('e', 6).like('f', '%x%').notLike('g', '%y%')"
              + ".isNull('h').isNotNull('i').in('j', [1, 2]).notIn('k', [3]).or().and().and { eq('l', 1) }.or { eq('m', 2) }.orderBy('n').orderByDesc('o').groupBy('p')"
              + ".select('a', 'b').selectOne().count().exists().page().page(2, 10).insert([a: 1]).insert([a: 1], 'id').batchInsert([[a: 1]]).update([a: 1]).update([a: 1], true).delete()\n"
              + "db.call('{call p(?)}'); db.call('{call p(?, ?)}', [a: 1]); db.call('{call p(?, ?)}', null, [registerOut: [[index: 2, sqlType: 'INTEGER']]])\n"
              + "fn.names(); fn.all(); fn.double(1); fn.double([n: 1])\n"
              + "req.getHeader('Accept'); req.getHeaderValues('X-A'); req.hasHeader('X-A'); req.getHeaderNames(); req.getBody(); req.getHttpMethod(); "
              + "req.getContentType(); req.getClientIp(); req.getRemoteAddr(); "
              + "resp.header('X-A', '1'); resp.status(202); resp.text('x', 'text/plain'); resp.redirect('/l', 301); resp.exit(4001, 'm', [a: 1])\n"
              + "return db.selectOne('select 1')"));
        // the reflection entry point keeps its name: a module method cannot be called getMethod, by design
        assertRejected("getMethod is a reflection entry point the name rule refuses whatever the receiver",
                "return req.getMethod()");
    }

    /**
     * F4 — the residual surface the notes keep, pinned. A command array held behind a {@code def} variable has the
     * static type Object, so the name rule — which refuses {@code execute} on the String and List receivers only —
     * does not reach it, and the runtime metaclass guard lists the String types and the List family, no array: the
     * spelling below compiles, and at run time nothing in the guard's list stands behind it. The declared-type
     * spelling is refused. This is a decision, not an oversight: the sandbox is not an isolation boundary and script
     * authors are trusted (agents-notes, the sandbox paragraph); the pin makes any change on either side visible.
     */
    @Test
    public void aCommandArrayBehindADefIsTheResidualTheNotesKeep() {
        Assert.assertNotNull("compiles today: the receiver is typed Object", ScriptSandboxConfiguration.createGroovyShell(new Binding())
                .parse("def cmd = ['ls'] as String[]; return cmd.execute()"));
        assertRejected("a declared String[] receiver unwraps to String, which the name rule lists",
                "String[] cmd = ['ls'] as String[]; return cmd.execute()");
        // the List family behind a def compiles too and is stopped at run time by the metaclass guard
        // (ScriptSandboxReceiversTest runs those); what is left is the array
        Assert.assertNotNull(ScriptSandboxConfiguration.createGroovyShell(new Binding()).parse("def cmd = ['ls']; return cmd.execute()"));
    }

    private static void assertRejected(String label, String script) {
        try {
            ScriptSandboxConfiguration.createGroovyShell(new Binding()).parse(script);
            Assert.fail("script should have been rejected by the sandbox: " + label + " -> " + script);
        } catch (CompilationFailedException expected) {
            Assert.assertTrue("compile failure, but not a sandbox rejection, for " + label + " -> " + expected.getMessage(),
                    String.valueOf(expected.getMessage()).contains(COMPILE_TIME_REJECTION_MARKER));
        } catch (Exception notFromTheSandbox) {
            Assert.fail("script failed for another reason than the sandbox for " + label + " -> " + notFromTheSandbox);
        }
    }

    private static Object evaluate(Binding binding, String script) {
        GroovyShell shell = ScriptSandboxConfiguration.createGroovyShell(binding);
        return shell.evaluate(script);
    }

}
