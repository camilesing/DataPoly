// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.persistence.entity.ScriptFunctionEntity;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The fn module over a registry fed by a mutable list (D2): the binding by order and by name, defaults and
 * required parameters, the type converters, the depth and cycle bounds, a broken body, and what the body
 * may and may not see — its parameters, the caller's modules (the very instances), fn; never the caller's
 * request parameters.
 */
public class FnVarModuleTest {

    private final List<ScriptFunctionEntity> rows = new ArrayList<>();
    private ScriptFunctionRegistry registry;

    @After
    public void cleanUp() {
        FnVarModule.callStack();
    }

    private static ScriptFunctionEntity function(String name, String parameters, String script) {
        return ScriptFunctionEntity.builder().name(name).parameters(parameters).script(script).enabled(true).build();
    }

    private FnVarModule fn(Map<String, Object> callerParams) {
        registry = new ScriptFunctionRegistry(() -> rows);
        Map<String, Object> callerModules = new HashMap<>();
        callerModules.put("req", new ReqVarModule(callerParams));
        callerModules.put("log", new LogVarModule());
        return new FnVarModule(registry, callerModules);
    }

    @Test
    public void theModuleNameIsFnAndItListsWhatMayBeCalled() {
        rows.add(function("double", "[{\"name\":\"n\",\"type\":\"LONG\",\"required\":true,\"remark\":\"the number\"}]", "return n * 2"));
        rows.add(function("broken", "[]", "return System.exit(0)"));
        rows.add(function("doc", "[]", "return 1"));
        rows.get(2).setDescription("documented");
        rows.get(2).setReturnType("Integer");
        FnVarModule fn = fn(new HashMap<>());
        Assert.assertEquals("fn", fn.getVarModuleName());
        Assert.assertEquals("a broken body is not callable", Arrays.asList("doc", "double"), fn.names());
        List<Map<String, Object>> docs = fn.all();
        Assert.assertEquals(2, docs.size());
        Map<String, Object> doubleDoc = docs.stream().filter(d -> "double".equals(d.get("name"))).findFirst().get();
        Assert.assertNull(doubleDoc.get("description"));
        List<FunctionParameter> parameters = (List<FunctionParameter>) doubleDoc.get("parameters");
        Assert.assertEquals("n", parameters.get(0).getName());
        Assert.assertTrue(parameters.get(0).isRequired());
        Assert.assertEquals(com.cs.common.enums.ParamTypeEnum.LONG, parameters.get(0).type());
    }

    @Test
    public void argumentsBindInOrderOrByNameWithDefaultsAndConverters() {
        rows.add(function("greet", "[{\"name\":\"who\",\"type\":\"STRING\",\"required\":true},"
                + "{\"name\":\"times\",\"type\":\"LONG\",\"required\":false,\"defaultValue\":\"2\"},"
                + "{\"name\":\"loud\",\"type\":\"BOOLEAN\",\"required\":false,\"defaultValue\":\"true\"}]",
                "def s = (loud ? who.toUpperCase() : who); return s * times"));
        FnVarModule fn = fn(new HashMap<>());
        Assert.assertEquals("HIHI", fn.invokeMethod("greet", new Object[]{"hi"}));
        Assert.assertEquals("hihi", fn.invokeMethod("greet", new Object[]{"hi", 2L, false}));
        // a String argument goes through the declared type's converter, as an API input would
        Assert.assertEquals("HIHIHI", fn.invokeMethod("greet", new Object[]{"hi", "3"}));
        Assert.assertEquals("HIHI", fn.invokeMethod("greet", Collections.singletonMap("who", "hi")));
        // the declared defaults apply by name too: times 2, loud true
        Assert.assertEquals("HEYHEY", fn.invokeMethod("greet", Collections.singletonMap("who", "hey")));
        // Groovy hands a single map argument as the args object itself
        Assert.assertEquals("HIHI", fn.invokeMethod("greet", Collections.singletonMap("who", "HI")));
        // a null required value: refused; a null optional: its default
        try {
            fn.invokeMethod("greet", new Object[]{null});
            Assert.fail("a required parameter with a null value is refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("greet.who"));
        }
        Assert.assertEquals("HIHI", fn.invokeMethod("greet", new Object[]{"hi", null}));
    }

    @Test
    public void theWrongShapeIsAnArgumentErrorNamingTheFunction() {
        rows.add(function("one", "[{\"name\":\"a\",\"type\":\"LONG\",\"required\":true}]", "return a"));
        FnVarModule fn = fn(new HashMap<>());
        List<Object[]> bad = new ArrayList<>();
        bad.add(new Object[]{1L, 2L});
        for (Object[] args : bad) {
            try {
                fn.invokeMethod("one", args);
                Assert.fail("too many positional arguments");
            } catch (CommonException e) {
                Assert.assertTrue(e.getMessage(), e.getMessage().contains("one takes 1, got 2"));
            }
        }
        try {
            fn.invokeMethod("one", new Object[0]);
            Assert.fail("a required parameter left out");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("one.a"));
        }
        try {
            Map<String, Object> withStranger = new HashMap<>();
            withStranger.put("a", 1L);
            withStranger.put("b", 2L);
            fn.invokeMethod("one", withStranger);
            Assert.fail("an unknown named argument");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("one.b"));
        }
        try {
            fn.invokeMethod("one", new Object[]{"not a number"});
            Assert.fail("a value the type cannot hold");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("a is not a LONG"));
        }
        try {
            fn.invokeMethod("no_such", new Object[0]);
            Assert.fail("no such function");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("no_such"));
        }
        Assert.assertTrue("no stack left behind", FnVarModule.callStack().isEmpty());
    }

    @Test
    public void aBrokenBodyIsRefusedWithItsLineAndNothingRuns() {
        rows.add(function("broken", "[]", "return 'x'.class"));
        FnVarModule fn = fn(new HashMap<>());
        try {
            fn.invokeMethod("broken", new Object[0]);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue(e.getMessage(), e.getMessage().startsWith("script.function.broken: broken (line 1"));
        }
    }

    @Test
    public void theDepthAndTheCycleAreBounded() {
        rows.add(function("down", "[{\"name\":\"n\",\"type\":\"LONG\",\"required\":true}]", "return n <= 0 ? 0 : fn.down(n - 1)"));
        FnVarModule fn = fn(new HashMap<>());
        Assert.assertEquals(0, ((Number) fn.invokeMethod("down", new Object[]{5L})).intValue());
        try {
            fn.invokeMethod("down", new Object[]{50L});
            Assert.fail("a recursion past the bound is refused");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("script.function.too.deep"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("down -> down"));
        }
        Assert.assertTrue("the stack is cleared after the refusal", FnVarModule.callStack().isEmpty());
        // mutual recursion ends at the same bound, the chain naming both
        rows.add(function("ping", "[]", "return fn.pong()"));
        rows.add(function("pong", "[]", "return fn.ping()"));
        registry.invalidate();
        try {
            fn.invokeMethod("ping", new Object[0]);
            Assert.fail("a mutual recursion is bounded too");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("script.function.too.deep"));
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("ping -> pong -> ping"));
        }
        Assert.assertTrue(FnVarModule.callStack().isEmpty());
    }

    @Test
    public void theBodySeesItsParametersAndTheCallersModulesButNotTheCallersParameters() {
        rows.add(function("who", "[{\"name\":\"x\",\"type\":\"LONG\",\"required\":true}]",
                "return [x: x, param: req.getParam('callerOnly'), hasCaller: binding.hasVariable('callerOnly'), "
                        + "hasX: binding.hasVariable('x'), modules: [db: binding.hasVariable('db'), log: binding.hasVariable('log'), fn: binding.hasVariable('fn')]]"));
        Map<String, Object> callerParams = new HashMap<>();
        callerParams.put("callerOnly", "the caller's");
        FnVarModule fn = fn(callerParams);
        Map<?, ?> answer = (Map<?, ?>) fn.invokeMethod("who", new Object[]{7L});
        Assert.assertEquals(7L, answer.get("x"));
        Assert.assertEquals("the caller's request parameters are not in the binding", Boolean.FALSE, answer.get("hasCaller"));
        Assert.assertEquals(Boolean.TRUE, answer.get("hasX"));
        Map<?, ?> modules = (Map<?, ?>) answer.get("modules");
        Assert.assertEquals(Boolean.FALSE, modules.get("db"));
        Assert.assertEquals(Boolean.TRUE, modules.get("log"));
        Assert.assertEquals(Boolean.TRUE, modules.get("fn"));
        // but req is the caller's very module: what it holds is what the caller's request holds
        Assert.assertEquals("the caller's", answer.get("param"));
    }

    @Test
    public void theRegistryReloadsPastTheIntervalAndSkipsTheDisabled() {
        AtomicInteger loads = new AtomicInteger();
        registry = new ScriptFunctionRegistry(() -> {
            loads.incrementAndGet();
            return rows;
        });
        FnVarModule fn = new FnVarModule(registry, Collections.emptyMap());
        Assert.assertTrue(fn.names().isEmpty());
        rows.add(function("late", "[]", "return 1"));
        Assert.assertTrue("within the interval the first (empty) load stands", fn.names().isEmpty());
        registry.invalidate();
        Assert.assertEquals(Arrays.asList("late"), fn.names());
        Assert.assertEquals(2, loads.get());
        Assert.assertTrue("a null or disabled row is not a function", registry.get("nope") == null);
    }
}
