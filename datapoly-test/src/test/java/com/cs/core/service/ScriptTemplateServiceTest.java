// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.dto.ScriptTemplateSaveRequest;
import com.cs.persistence.dao.ScriptTemplateDao;
import com.cs.persistence.entity.ScriptTemplateEntity;
import com.cs.testing.ReflectionTestSupport;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The script templates' save path (round 3, D1): what a template must be, a builtin's refusal to change or go,
 * and the idempotent built-in upsert by name.
 */
public class ScriptTemplateServiceTest {

    /** The rows by id and by name; a plain stand-in for the DAO. */
    private static final class FakeTemplateDao extends ScriptTemplateDao {
        final Map<Long, ScriptTemplateEntity> byId = new LinkedHashMap<>();
        long next = 1;

        @Override
        public void insert(ScriptTemplateEntity entity) {
            entity.setId(next++);
            byId.put(entity.getId(), entity);
        }

        @Override
        public ScriptTemplateEntity getById(Long id) {
            return byId.get(id);
        }

        @Override
        public ScriptTemplateEntity getByName(String name) {
            return byId.values().stream().filter(e -> name.equals(e.getName())).findFirst().orElse(null);
        }

        @Override
        public List<ScriptTemplateEntity> listAll(String searchText, String engine) {
            return new ArrayList<>(byId.values());
        }

        @Override
        public List<ScriptTemplateEntity> listEnabled(String engine) {
            List<ScriptTemplateEntity> rows = new ArrayList<>();
            for (ScriptTemplateEntity e : byId.values()) {
                if (Boolean.TRUE.equals(e.getEnabled()) && (null == engine || engine.equals(e.getEngine()))) {
                    rows.add(e);
                }
            }
            return rows;
        }

        @Override
        public void updateById(ScriptTemplateEntity entity) {
            byId.put(entity.getId(), entity);
        }

        @Override
        public void deleteById(Long id) {
            byId.remove(id);
        }

        @Override
        public boolean existsByName(String name) {
            return null != getByName(name);
        }
    }

    private final FakeTemplateDao dao = new FakeTemplateDao();
    private final ScriptTemplateService service = new ScriptTemplateService();

    public ScriptTemplateServiceTest() {
        ReflectionTestSupport.setField(service, "scriptTemplateDao", dao);
    }

    private static ScriptTemplateSaveRequest request(String name, String engine, String script) {
        ScriptTemplateSaveRequest request = new ScriptTemplateSaveRequest();
        request.setName(name);
        request.setEngine(engine);
        request.setScript(script);
        request.setParams(Arrays.asList(com.cs.testing.fixtures.ItemParams.of("id",
                com.cs.common.enums.ParamTypeEnum.LONG, com.cs.common.enums.ParamLocationEnum.REQUEST_FORM, false, true)));
        request.setEnabled(true);
        return request;
    }

    @Test
    public void aTemplateNeedsANameAnEngineAndABodyThatCompilesWhenItIsGroovy() {
        Long id = service.create(request("paged", "SQL", "select 1"), "alice");
        Assert.assertEquals(Long.valueOf(1), id);
        ScriptTemplateEntity stored = dao.getById(id);
        Assert.assertEquals("SQL", stored.getEngine());
        Assert.assertEquals(Boolean.FALSE, stored.getBuiltin());
        Assert.assertEquals("alice", stored.getCreateBy());
        Assert.assertTrue(stored.getParams().contains("\"name\":\"id\""));
        for (ScriptTemplateSaveRequest bad : Arrays.asList(request(null, "SQL", "select 1"), request("x", "NOSUCH", "select 1"),
                request("x", "SQL", " "), request("x", "SCRIPT", "def a = ("), request("x", "SCRIPT", "return System.exit(0)"))) {
            try {
                service.create(bad, "alice");
                Assert.fail("must be refused: " + bad.getName() + "/" + bad.getEngine());
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
        Assert.assertEquals("nothing of the refused ones was written", 1, dao.byId.size());
        try {
            service.create(request("paged", "SQL", "select 1"), "alice");
            Assert.fail("the name is unique");
        } catch (CommonException e) {
            Assert.assertEquals("api.template.name.taken", e.getMessage());
        }
        Assert.assertEquals("an SQL body is not compiled; a validation declaration on its parameter still is",
                Long.valueOf(2), service.create(request("masked", "SQL", "select 2"), "alice"));
    }

    @Test
    public void aBuiltinIsNeitherEditableNorDeletableAndTheUpsertIsByIdempotentName() {
        List<ScriptTemplateSaveRequest> builtins = Arrays.asList(request("paged-query", "SQL", "select 1"),
                request("tx-write", "SCRIPT", "return 1"));
        Assert.assertEquals("both inserted", 2, service.upsertBuiltins(builtins));
        Assert.assertEquals(Boolean.TRUE, dao.getByName("paged-query").getBuiltin());
        Assert.assertEquals("system", dao.getByName("paged-query").getCreateBy());
        // again with a changed wording: refreshed in place, same rows, nothing duplicated
        List<ScriptTemplateSaveRequest> refreshed = Arrays.asList(request("paged-query", "SQL", "select 2"),
                request("tx-write", "SCRIPT", "return 1"));
        Assert.assertEquals("both refreshed", 2, service.upsertBuiltins(refreshed));
        Assert.assertEquals(2, dao.byId.size());
        Assert.assertEquals("select 2", dao.getByName("paged-query").getScript());
        // a builtin refuses to change or go
        ScriptTemplateSaveRequest edit = request("paged-query", "SQL", "select 9");
        edit.setId(dao.getByName("paged-query").getId());
        try {
            service.update(edit, "alice");
            Assert.fail("a builtin is read-only");
        } catch (CommonException e) {
            Assert.assertEquals("api.template.builtin.readonly", e.getMessage());
        }
        try {
            service.delete(dao.getByName("paged-query").getId());
            Assert.fail("a builtin stays");
        } catch (CommonException e) {
            Assert.assertEquals("api.template.builtin.readonly", e.getMessage());
        }
        // a user's template of the same name as a later builtin: theirs stays
        Long mine = service.create(request("mine", "SQL", "select 1"), "alice");
        Assert.assertEquals("the user's is left alone", 0, service.upsertBuiltins(Arrays.asList(request("mine", "SQL", "select 2"))));
        Assert.assertEquals("select 1", dao.getById(mine).getScript());
        // a user's template updates whole and deletes
        ScriptTemplateSaveRequest change = request("renamed", "SQL", "select 3");
        change.setId(mine);
        service.update(change, "bob");
        Assert.assertEquals("renamed", dao.getById(mine).getName());
        Assert.assertEquals("bob", dao.getById(mine).getUpdateBy());
        service.delete(mine);
        Assert.assertNull(dao.getById(mine));
    }
}
