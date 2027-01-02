// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.EntitySearchRequest;
import com.cs.core.dto.ScriptFunctionResponse;
import com.cs.core.dto.ScriptFunctionSaveRequest;
import com.cs.core.dto.ScriptFunctionUsageResponse;
import com.cs.core.exec.module.FunctionParameter;
import com.cs.core.exec.module.ScriptFunctionRegistry;
import com.cs.persistence.dao.ApiAssignmentDao;
import com.cs.persistence.dao.ApiContextDao;
import com.cs.persistence.dao.ScriptFunctionDao;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.entity.ScriptFunctionEntity;
import com.cs.common.enums.ExecuteEngineEnum;
import com.cs.core.datatask.DataTaskTestSupport;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The shared functions' management (D3): the save path refuses what the sandbox refuses, a name that reads like
 * a module or a keyword, a duplicate parameter; an update cannot rename; a save invalidates the manager's
 * registry; the usage listing finds the APIs whose script calls the function by text.
 */
public class ScriptFunctionServiceTest {

    private final List<ScriptFunctionEntity> rows = new ArrayList<>();
    private final AtomicInteger nextId = new AtomicInteger(10);
    private ScriptFunctionService service;
    private ScriptFunctionRegistry registry;
    private List<ApiContextEntity> contexts;

    @Before
    public void wire() {
        service = new ScriptFunctionService();
        // the loader answers what the real DAO's listEnabled answers: the enabled rows only
        registry = new ScriptFunctionRegistry(() -> {
            List<ScriptFunctionEntity> enabled = new ArrayList<>();
            for (ScriptFunctionEntity row : rows) {
                if (Boolean.TRUE.equals(row.getEnabled())) {
                    enabled.add(row);
                }
            }
            return enabled;
        });
        DataTaskTestSupport.setField(service, "functionRegistry", registry);
        DataTaskTestSupport.setField(service, "scriptFunctionDao", new ScriptFunctionDao() {
            @Override
            public void insert(ScriptFunctionEntity entity) {
                entity.setId((long) nextId.getAndIncrement());
                rows.add(entity);
            }

            @Override
            public ScriptFunctionEntity getById(Long id) {
                for (ScriptFunctionEntity row : rows) {
                    if (row.getId().equals(id)) {
                        return row;
                    }
                }
                return null;
            }

            @Override
            public boolean existsByName(String name) {
                for (ScriptFunctionEntity row : rows) {
                    if (row.getName().equals(name)) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public void updateById(ScriptFunctionEntity entity) {
                for (int i = 0; i < rows.size(); i++) {
                    if (rows.get(i).getId().equals(entity.getId())) {
                        rows.set(i, entity);
                    }
                }
            }

            @Override
            public void deleteById(Long id) {
                rows.removeIf(row -> row.getId().equals(id));
            }

            @Override
            public List<ScriptFunctionEntity> listAll(String searchText) {
                return new ArrayList<>(rows);
            }
        });
        contexts = new ArrayList<>();
        DataTaskTestSupport.setField(service, "apiContextDao", new ApiContextDao() {
            @Override
            public List<ApiContextEntity> searchByContent(String pattern, String engine) {
                // the fake answers the literal: everything holding fn.<name>( as the pattern spells it
                List<ApiContextEntity> found = new ArrayList<>();
                for (ApiContextEntity context : contexts) {
                    String name = pattern.substring(pattern.indexOf("fn.") + 3, pattern.indexOf("("));
                    if (context.getSqlText().contains("fn." + name + "(")) {
                        found.add(context);
                    }
                }
                return found;
            }
        });
        DataTaskTestSupport.setField(service, "apiAssignmentDao", new ApiAssignmentDao() {
            @Override
            public List<ApiAssignmentEntity> getByIds(List<Long> ids) {
                List<ApiAssignmentEntity> found = new ArrayList<>();
                for (Long id : ids) {
                    ApiAssignmentEntity api = new ApiAssignmentEntity();
                    api.setId(id);
                    api.setName("api-" + id);
                    api.setPath("/api/" + id);
                    api.setEngine(ExecuteEngineEnum.SCRIPT);
                    found.add(api);
                }
                return found;
            }
        });
    }

    private static ScriptFunctionSaveRequest request(String name, String parameters, String script) {
        ScriptFunctionSaveRequest request = new ScriptFunctionSaveRequest();
        request.setName(name);
        request.setParameters(parse(parameters));
        request.setScript(script);
        return request;
    }

    private static List<FunctionParameter> parse(String json) {
        return com.cs.persistence.util.JsonUtils.toBeanType(json,
                new com.fasterxml.jackson.core.type.TypeReference<List<FunctionParameter>>() {
                });
    }

    private static ScriptFunctionSaveRequest valid() {
        return request("double", "[{\"name\":\"n\",\"type\":\"LONG\",\"required\":true}]", "return n * 2");
    }

    @Test
    public void createValidatesCompilesAndInvalidatesTheRegistry() {
        Assert.assertTrue("nothing loaded yet", registry.names().isEmpty());
        Long id = service.create(valid(), "alice");
        Assert.assertEquals(Long.valueOf(10), id);
        ScriptFunctionResponse detail = service.detail(id);
        Assert.assertEquals("double", detail.getName());
        Assert.assertEquals(Boolean.TRUE, detail.getEnabled());
        Assert.assertEquals("alice", detail.getCreateBy());
        Assert.assertEquals(1, detail.getParameters().size());
        Assert.assertEquals("n", detail.getParameters().get(0).getName());
        Assert.assertEquals(Boolean.TRUE, detail.getParameters().get(0).getRequired());
        // the save invalidated the manager's registry: the next ask loads the new function
        Assert.assertEquals(Arrays.asList("double"), registry.names());
        // a blank optional description is stored as null, not as blanks
        Assert.assertNull(detail.getDescription());
    }

    @Test
    public void theSavePathRefusesWhatTheEditorMustNotSave() {
        List<ScriptFunctionSaveRequest> refused = new ArrayList<>();
        refused.add(request("Double", "[]", "return 1"));                       // uppercase first letter
        refused.add(request("2x", "[]", "return 1"));                           // digit first
        refused.add(request("with dash", "[]", "return 1"));
        refused.add(request("a.b", "[]", "return 1"));
        refused.add(request("db", "[]", "return 1"));                           // a module variable
        refused.add(request("req", "[]", "return 1"));
        refused.add(request("fn", "[]", "return 1"));
        refused.add(request("def", "[]", "return 1"));                          // a Groovy keyword
        refused.add(request("return", "[]", "return 1"));
        refused.add(request("it", "[]", "return 1"));
        refused.add(request("ok", null, "return 1"));                           // no declaration
        refused.add(request("ok", "[{\"name\":\"bad name\",\"type\":\"STRING\"}]", "return 1"));
        refused.add(request("ok", "[{\"name\":\"a\",\"type\":\"STRING\"},{\"name\":\"a\",\"type\":\"STRING\"}]", "return 1"));
        refused.add(request("ok", "[]", " "));
        refused.add(request("ok", "[]", "return System.exit(0)"));               // the sandbox
        refused.add(request("ok", "[]", "return 'x'.class"));
        refused.add(request("ok", "[]", "def broken = ("));
        for (ScriptFunctionSaveRequest bad : refused) {
            try {
                service.create(bad, "alice");
                Assert.fail("must be refused: " + bad.getName() + " / " + bad.getScript());
            } catch (CommonException e) {
                Assert.assertEquals(bad.getName(), ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
        // the diagnostic carries the line
        try {
            service.create(request("ok", "[]", "return 1\nreturn 'x'.class"), "alice");
            Assert.fail();
        } catch (CommonException e) {
            // the key carries the line among its arguments; the text itself is the bundles' (resolved elsewhere)
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("script.function.script.invalid"));
        }
        Assert.assertTrue("nothing was saved", rows.isEmpty());
        // a name taken
        service.create(valid(), "alice");
        try {
            service.create(valid(), "alice");
            Assert.fail("a duplicate name is refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, e.getCode());
        }
        // a 64-character name passes, 65 does not
        StringBuilder name = new StringBuilder("a");
        while (name.length() < 64) {
            name.append('b');
        }
        service.create(request(name.toString(), "[]", "return 1"), "alice");
        try {
            service.create(request(name + "c", "[]", "return 1"), "alice");
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void anUpdateReplacesTheRowAndCannotRename() {
        Long id = service.create(valid(), "alice");
        ScriptFunctionSaveRequest update = request("double", "[]", "return 42");
        update.setId(id);
        update.setDescription("the answer");
        update.setReturnType("Integer");
        update.setEnabled(false);
        service.update(update, "bob");
        ScriptFunctionResponse after = service.detail(id);
        Assert.assertEquals("return 42", after.getScript());
        Assert.assertEquals("the answer", after.getDescription());
        Assert.assertEquals("Integer", after.getReturnType());
        Assert.assertEquals(Boolean.FALSE, after.getEnabled());
        Assert.assertEquals("the whole row is replaced: the parameters are gone", 0, after.getParameters().size());
        Assert.assertEquals("the creator stays", "alice", after.getCreateBy());
        Assert.assertEquals("bob", after.getUpdateBy());
        // enabled=false: out of the registry
        Assert.assertTrue(registry.names().isEmpty());
        // a rename is refused, whatever the body
        ScriptFunctionSaveRequest rename = request("tripled", "[]", "return 3");
        rename.setId(id);
        try {
            service.update(rename, "bob");
            Assert.fail("a rename is refused");
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("script.function.rename.refused"));
        }
        Assert.assertEquals("double", service.detail(id).getName());
        // the same name, trimmed, is the function's own: allowed
        ScriptFunctionSaveRequest same = request(" double ", "[]", "return 43");
        same.setId(id);
        service.update(same, "bob");
        Assert.assertEquals("return 43", service.detail(id).getScript());
        // an update without id or of nothing: refused
        try {
            service.update(request("double", "[]", "return 1"), "bob");
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("script.function.id.required"));
        }
        ScriptFunctionSaveRequest ghost = request("ghost", "[]", "return 1");
        ghost.setId(999L);
        try {
            service.update(ghost, "bob");
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
        // delete: gone, and out of the registry
        service.delete(id);
        try {
            service.detail(id);
            Assert.fail("deleted: not found");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
        Assert.assertTrue(rows.isEmpty());
    }

    @Test
    public void theUsageListingFindsTheCallersByText() {
        Long id = service.create(valid(), "alice");
        ApiContextEntity caller = new ApiContextEntity("def a = 1\ndef x = fn.double(a)  // twice\nreturn x");
        caller.setApiId(7L);
        ApiContextEntity other = new ApiContextEntity("return fn.triple(1)");
        other.setApiId(8L);
        ApiContextEntity commented = new ApiContextEntity("// fn.double(1) is what we used to call");
        commented.setApiId(9L);
        contexts.add(caller);
        contexts.add(other);
        contexts.add(commented);
        List<ScriptFunctionUsageResponse> usages = service.usages(id);
        Assert.assertEquals(2, usages.size());
        ScriptFunctionUsageResponse first = usages.get(0);
        Assert.assertEquals(Long.valueOf(7), first.getApiId());
        Assert.assertEquals("api-7", first.getName());
        Assert.assertEquals("/api/7", first.getPath());
        Assert.assertEquals("SCRIPT", first.getEngine());
        Assert.assertEquals("the first line holding the call", 2, first.getLine());
        Assert.assertEquals("def x = fn.double(a)  // twice", first.getSnippet());
        Assert.assertEquals(Long.valueOf(9), usages.get(1).getApiId());
        // a function nobody calls
        Long lonely = service.create(request("lonely", "[]", "return 1"), "alice");
        Assert.assertTrue(service.usages(lonely).isEmpty());
        // a missing function
        try {
            service.usages(999L);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
        // a long line is cut to eighty characters
        StringBuilder longLine = new StringBuilder("fn.double(1) // ");
        while (longLine.length() < 120) {
            longLine.append('x');
        }
        ApiContextEntity longCall = new ApiContextEntity(longLine.toString());
        longCall.setApiId(7L);
        contexts.clear();
        contexts.add(longCall);
        Assert.assertEquals(80, service.usages(id).get(0).getSnippet().length());
    }

    @Test
    public void theListIsPagedAndReadsWhatWasSaved() {
        service.create(valid(), "alice");
        service.create(request("triple", "[]", "return 3"), "alice");
        EntitySearchRequest request = new EntitySearchRequest();
        request.setPage(1);
        request.setSize(10);
        List<ScriptFunctionResponse> page = service.list(request).getData();
        Assert.assertEquals(2, page.size());
        Assert.assertEquals("the validate endpoint answers the compiler's diagnostics", 0, service.validateScript("return 1").size());
        Assert.assertEquals(1, service.validateScript("return System.exit(0)").size());
        Assert.assertTrue(service.validateScript("return System.exit(0)").get(0).isSandbox());
    }
}
