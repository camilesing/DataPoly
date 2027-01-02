// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.cs.common.consts.Constants;
import com.cs.common.dto.ApiIdVersion;
import com.cs.common.dto.ItemParam;
import com.cs.common.dto.PageResult;
import com.cs.common.dto.ParamValue;
import com.cs.common.enums.*;
import com.cs.common.exception.*;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.driver.DriverLoadService;
import com.cs.core.dto.ApiAssignmentBaseResponse;
import com.cs.core.dto.ApiAssignmentDetailResponse;
import com.cs.core.dto.ApiAssignmentSaveRequest;
import com.cs.core.dto.ApiContentSearchRequest;
import com.cs.core.dto.ApiContentSearchResponse;
import com.cs.core.dto.ApiDebugExecuteRequest;
import com.cs.core.dto.ApiOnlineSearchRequest;
import com.cs.core.dto.AssignmentPublishRequest;
import com.cs.core.dto.AssignmentSearchRequest;
import com.cs.core.dto.DataTypeFormatMapValue;
import com.cs.core.dto.EntitySearchRequest;
import com.cs.core.dto.ScriptCompletionCatalog;
import com.cs.core.dto.ScriptDiagnostic;
import com.cs.core.dto.ScriptMethodDoc;
import com.cs.core.dto.ScriptModuleDoc;
import com.cs.core.dto.ScriptValidateResponse;
import com.cs.core.dto.SqlParamParseResponse;
import com.cs.core.dto.VersionCommitResponse;
import com.cs.core.dto.VersionDetailResponse;
import com.cs.core.extension.ApiAssignmentPostProcessor;
import com.cs.core.extension.ApiAssignmentPostProcessors;
import com.cs.core.extension.ApiAssignmentUpdateEvent;
import com.cs.core.extension.ApiDebugPostContext;
import com.cs.core.extension.ApiUpdatePostContext;
import com.cs.persistence.dao.ApiAssignmentDao;
import com.cs.persistence.dao.ApiGroupDao;
import com.cs.persistence.dao.ApiModuleDao;
import com.cs.persistence.dao.ApiOnlineDao;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.dao.VersionCommitDao;
import com.cs.persistence.entity.ApiAssignmentEntity;
import com.cs.persistence.entity.ApiContextEntity;
import com.cs.persistence.entity.ApiGroupEntity;
import com.cs.persistence.entity.ApiModuleEntity;
import com.cs.persistence.entity.ApiOnlineEntity;
import com.cs.persistence.entity.DataSourceEntity;
import com.cs.persistence.entity.VersionCommitEntity;
import com.cs.persistence.util.JsonUtils;
import com.cs.testing.fixtures.ApiAssignments;
import com.cs.testing.fixtures.DataSources;
import com.cs.testing.fixtures.ItemParams;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.cs.testing.ServletTestSupport;
import org.springframework.mock.web.MockHttpServletResponse;
import com.github.pagehelper.PageHelper;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.*;

import static org.junit.Assert.*;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import com.cs.common.util.BundleMessages;
import com.cs.common.util.I18nUtils;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.*;

/**
 * Deploy/rollback version ownership validation test (A3): a commit that does not exist or belongs to another API must be rejected,
 * so another API's version content can no longer be deployed/rolled back onto this API, and the NPE 500 is gone.
 * Also covers the postUpdate extension hook of {@code updateAssignment}, and that the list endpoint serves
 * drafts and online interfaces out of the assignment table alone - the {@code online} flag is a tri-state
 * filter over that one source, never a switch to the online snapshot table.
 * The {@link Harness} based tests below additionally cover create/update validation, cache key contracts,
 * the GRAPHQL save-time contract, detail/delete/publish/deploy/retire/group updates, version browsing and
 * the debug-execute parameter pipeline (validation, mapping and execution failure reporting).
 */
public class ApiAssignmentServiceTest {

    private static final String VALID_SDL = "type Query {\n"
            + "  users(id: Long): [User]\n"
            + "    @sql(sql: \"\"\"SELECT id, name FROM t_user WHERE 1=1\n"
            + "      <if test=\"id != null\"> AND id = #{id}</if>\"\"\")\n"
            + "}\n"
            + "type User { id: Long  name: String }\n";

    @Test
    public void rejectNullCommit() {
        try {
            ApiAssignmentService.requireOwnedCommit(1L, 100L, null);
            Assert.fail("Expected CommonException for missing commit.");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    @Test
    public void rejectMismatchedCommit() {
        VersionCommitEntity commit = VersionCommitEntity.builder().id(100L).bizId(2L).version(1).build();
        try {
            ApiAssignmentService.requireOwnedCommit(1L, 100L, commit);
            Assert.fail("Expected CommonException for mismatched commit.");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void acceptOwnedCommit() {
        VersionCommitEntity commit = VersionCommitEntity.builder().id(100L).bizId(1L).version(3).build();
        Assert.assertSame(commit, ApiAssignmentService.requireOwnedCommit(1L, 100L, commit));
    }

    @Test
    public void updateAssignmentFiresPostProcessing() {
        ApiAssignmentEntity exists = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        UpdateHarness harness = wireUpdateService(exists);

        harness.service.updateAssignment(validUpdateRequest());

        Assert.assertEquals(1, harness.updated.size());
        Assert.assertEquals(1, harness.fired.size());
        ApiUpdatePostContext context = harness.fired.get(0);
        Assert.assertSame(harness.updated.get(0), context.getEntity());
        Assert.assertEquals(Long.valueOf(1L), context.getEntity().getId());
        Assert.assertEquals(NamingStrategyEnum.CAMEL_CASE, context.getEntity().getNamingStrategy());
        Assert.assertEquals(1, harness.events.size());
        ApiAssignmentUpdateEvent event = (ApiAssignmentUpdateEvent) harness.events.get(0);
        Assert.assertSame(context, event.getContext());
    }

    @Test
    public void updateAssignmentSkipsPostProcessingWhenValidationFails() {
        ApiAssignmentEntity exists = ApiAssignments.stored(1L, HttpMethodEnum.POST, "/demo");
        UpdateHarness harness = wireUpdateService(exists);

        try {
            harness.service.updateAssignment(validUpdateRequest());
            Assert.fail("Expected CommonException for method change.");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(harness.updated.isEmpty());
        Assert.assertTrue(harness.fired.isEmpty());
        Assert.assertTrue(harness.events.isEmpty());
    }

    @Test
    public void updateAssignmentStoresPlainSqlVerbatim() {
        ApiAssignmentEntity exists = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        UpdateHarness harness = wireUpdateService(exists);
        // an author's statement, dynamic tags and comparison operators both written as they read
        String sql = "select id from t_order <where>"
                + "<if test='dt != null'> and dt >= #{dt} </if>"
                + "<if test='amount != null and amount <= 100'> and amount <= #{amount} </if>"
                + "</where> and name like 'A&B%'";
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withContextList(Collections.singletonList(sql));

        harness.service.updateAssignment(request);

        Assert.assertEquals(1, harness.updated.size());
        Assert.assertEquals(sql, harness.updated.get(0).getContextList().get(0).getSqlText());
    }

    @Test
    public void createAssignmentAcceptsGraphqlVariablesObjectWithoutChildren() {
        CreateHarness harness = wireCreateService();

        harness.service.createAssignment(validGraphqlCreateRequest());

        Assert.assertEquals(1, harness.inserted.size());
        List<ItemParam> stored = harness.inserted.get(0).getParams();
        Assert.assertEquals(2, stored.size());
        Assert.assertEquals(Constants.PARAM_GRAPHQL_QUERY, stored.get(0).getName());
        Assert.assertEquals(ParamTypeEnum.STRING, stored.get(0).getType());
        Assert.assertEquals(Constants.PARAM_GRAPHQL_VARIABLES, stored.get(1).getName());
        Assert.assertEquals(ParamTypeEnum.OBJECT, stored.get(1).getType());
        Assert.assertTrue(stored.get(1).getChildren().isEmpty());
    }

    @Test
    public void updateAssignmentAcceptsGraphqlVariablesObjectWithoutChildren() {
        ApiAssignmentEntity exists = ApiAssignments.stored(1L, HttpMethodEnum.POST, "/demo");
        UpdateHarness harness = wireUpdateService(exists);

        harness.service.updateAssignment(validGraphqlUpdateRequest());

        Assert.assertEquals(1, harness.updated.size());
        List<ItemParam> stored = harness.updated.get(0).getParams();
        Assert.assertEquals(2, stored.size());
        Assert.assertEquals(ParamTypeEnum.OBJECT, stored.get(1).getType());
        Assert.assertTrue(stored.get(1).getChildren().isEmpty());
    }

    @Test
    public void createAssignmentStillRejectsObjectParamWithoutChildrenForSqlEngine() {
        CreateHarness harness = wireCreateService();

        ApiAssignmentSaveRequest request = validGraphqlCreateRequest();
        request.setEngine(ExecuteEngineEnum.SQL);
        request.setParams(graphqlSubmittedParams());
        try {
            harness.service.createAssignment(request);
            Assert.fail("Expected CommonException for object param without children.");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(harness.inserted.isEmpty());
    }

    @Test
    public void parseSqlParamsAcceptsPlainComparisonOperators() {
        List<SqlParamParseResponse> parsed = new ApiAssignmentService()
                .parseSqlParams("select id from t_order "
                        + "where dt >= #{dt} and amount <= #{amount} and status <> #{status} and name like 'A&B%'");

        List<String> names = new ArrayList<>();
        for (SqlParamParseResponse response : parsed) {
            names.add(response.getName());
        }
        Assert.assertEquals(Arrays.asList("dt", "amount", "status"), names);
    }

    @Test
    public void parseSqlParamsNestsObjectChildrenUnderTheirParent() {
        List<SqlParamParseResponse> parsed = new ApiAssignmentService()
                .parseSqlParams("select * from t_order where user = #{user.name} and id = #{id}");

        SqlParamParseResponse parent = null;
        SqlParamParseResponse plain = null;
        for (SqlParamParseResponse response : parsed) {
            if ("user".equals(response.getName())) {
                parent = response;
            }
            if ("id".equals(response.getName())) {
                plain = response;
            }
        }
        Assert.assertNotNull("dotted parameter must introduce its object root", parent);
        Assert.assertEquals(1, parent.getChildren().size());
        Assert.assertEquals("name", parent.getChildren().get(0).getName());
        Assert.assertNotNull(plain);
        Assert.assertTrue("a plain parameter must not adopt children", plain.getChildren().isEmpty());
    }

    @Test
    public void completionsExposeScriptSyntaxAndCommentedModuleMethods() {
        List<com.cs.core.dto.ScriptEditorCompletion> completions = new ApiAssignmentService().completions().getItems();

        Assert.assertFalse(completions.isEmpty());
        boolean hasSyntax = false;
        boolean hasDbModule = false;
        for (com.cs.core.dto.ScriptEditorCompletion completion : completions) {
            if ("foreach".equals(completion.getCaption())) {
                hasSyntax = true;
            }
            if (null != completion.getCaption() && completion.getCaption().startsWith("db.")) {
                hasDbModule = true;
                Assert.assertTrue("method completion value should be insertable",
                        completion.getValue().startsWith("db."));
            }
        }
        Assert.assertTrue("script syntax completions must be served", hasSyntax);
        Assert.assertTrue("@Comment annotated module methods must be served", hasDbModule);
    }

    /** The structured half of the catalog: what a completion needs to answer after a module's dot. */
    /** F4: the post script is validated on the SQL and GraphQL engines at save and update, ignored on SCRIPT, and a blank clears it. */
    @Test
    public void thePostScriptIsValidatedForSqlAndGraphqlAndClearedWhenBlank() {
        // a SQL API with a compiling post script: saved, trimmed
        CreateHarness ok = wireCreateService();
        ApiAssignmentSaveRequest valid = validCreateRequest();
        valid.setEngine(ExecuteEngineEnum.SQL);
        valid.setPostScript("  return result  ");
        ok.service.createAssignment(valid);
        Assert.assertEquals("return result", ok.inserted.get(0).getPostScript());
        // a post script the sandbox refuses: refused with the first diagnostic's position
        CreateHarness bad = wireCreateService();
        ApiAssignmentSaveRequest refused = validCreateRequest();
        refused.setEngine(ExecuteEngineEnum.SQL);
        refused.setPostScript("return 'x'.class");
        try {
            bad.service.createAssignment(refused);
            Assert.fail("a sandbox refusal in the post script must refuse the save");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("api.script.invalid"));
        }
        Assert.assertTrue(bad.inserted.isEmpty());
        // one that does not parse
        CreateHarness broken = wireCreateService();
        ApiAssignmentSaveRequest syntax = validCreateRequest();
        syntax.setEngine(ExecuteEngineEnum.GRAPHQL);
        syntax.setContextList(Collections.singletonList(VALID_SDL));
        syntax.setParams(graphqlSubmittedParams());
        syntax.setPostScript("def broken = (");
        try {
            broken.service.createAssignment(syntax);
            Assert.fail("a syntax error in the post script must refuse the save");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        // the SCRIPT engine ignores the column: an uncompilable post script does not refuse the save
        CreateHarness script = wireCreateService();
        ApiAssignmentSaveRequest own = validCreateRequest();
        own.setEngine(ExecuteEngineEnum.SCRIPT);
        own.setContextList(Collections.singletonList("return 1"));
        own.setPostScript("return System.exit(0)");
        script.service.createAssignment(own);
        Assert.assertEquals("stored as given, never validated on SCRIPT", "return System.exit(0)", script.inserted.get(0).getPostScript());
        // blank clears
        CreateHarness blank = wireCreateService();
        ApiAssignmentSaveRequest none = validCreateRequest();
        none.setEngine(ExecuteEngineEnum.SQL);
        none.setPostScript("   ");
        blank.service.createAssignment(none);
        Assert.assertNull(blank.inserted.get(0).getPostScript());
    }

    /** F4: an update replaces the whole row, so a request without the post script clears the stored one. */
    @Test
    public void anUpdateWithoutThePostScriptClearsIt() {
        ApiAssignmentEntity stored = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        stored.setPostScript("return result");
        UpdateHarness harness = wireUpdateService(stored);
        ApiAssignmentSaveRequest request = validUpdateRequest();
        request.setPostScript(null);
        harness.service.updateAssignment(request);
        Assert.assertEquals("the whole row is replaced: a missing post script comes back null",
                null, harness.updated.get(0).getPostScript());
        // and one that carries it keeps it
        UpdateHarness kept = wireUpdateService(stored);
        ApiAssignmentSaveRequest with = validUpdateRequest();
        with.setPostScript("return 'x'");
        kept.service.updateAssignment(with);
        Assert.assertEquals("return 'x'", kept.updated.get(0).getPostScript());
        // a refused one refuses the update
        UpdateHarness refused = wireUpdateService(stored);
        ApiAssignmentSaveRequest bad = validUpdateRequest();
        bad.setPostScript("return 'x'.class");
        try {
            refused.service.updateAssignment(bad);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    /** The declared validations are checked at save (round 3, B): a regex that does not compile, an expression that does not parse, a default that fails its own validation. */
    @Test
    public void theValidationDeclarationsAreCheckedAtSaveAndUpdate() {
        CreateHarness harness = wireCreateService();
        ApiAssignmentSaveRequest request = validCreateRequest();
        ItemParam name = ItemParams.of("name", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_FORM, false, false);
        name.setValidationRegex("([a-z+");
        request.setParams(Collections.singletonList(name));
        try {
            harness.service.createAssignment(request);
            Assert.fail("a regex that does not compile");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("api.param.validation.invalid"));
        }
        name.setValidationRegex("[a-z]+");
        name.setValidationExpr("#value >");
        try {
            harness.service.createAssignment(request);
            Assert.fail("an expression that does not parse");
        } catch (CommonException e) {
            Assert.assertEquals("the reason is a message argument, not visible without a message source",
                    "api.param.validation.invalid", e.getMessage());
        }
        name.setValidationExpr("#value == 'ab'");
        name.setDefaultValue("A");
        try {
            harness.service.createAssignment(request);
            Assert.fail("a default that fails its own validation");
        } catch (CommonException e) {
            Assert.assertEquals("api.param.validation.invalid", e.getMessage());
        }
        name.setDefaultValue("ab");
        harness.service.createAssignment(request);
        Assert.assertEquals("saved once the declaration is usable", 1, harness.inserted.size());
        Assert.assertEquals("ab", harness.inserted.get(0).getParams().get(0).getDefaultValue());
        // the update path checks the same way
        ApiAssignmentEntity stored = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        UpdateHarness update = wireUpdateService(stored);
        ApiAssignmentSaveRequest change = validUpdateRequest();
        ItemParam bad = ItemParams.of("name", ParamTypeEnum.STRING, ParamLocationEnum.REQUEST_FORM, false, false);
        bad.setValidationExpr("T(java.lang.Runtime)"); // parses, but no type reference is ever usable here
        change.setParams(Collections.singletonList(bad));
        try {
            update.service.updateAssignment(change);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(update.updated.isEmpty());
    }

    /** The debug run refuses a value the declared validation declines before anything runs (round 3, B). */
    @Test
    public void debugExecuteRefusesAValueTheValidationDeclinesBeforeRunning() throws Exception {
        Harness harness = new Harness();
        ApiDebugExecuteRequest request = debugRequest();
        com.cs.common.dto.ParamValue name = new com.cs.common.dto.ParamValue();
        name.setName("name");
        name.setType(com.cs.common.enums.ParamTypeEnum.STRING);
        name.setRequired(true);
        name.setValue("ABC");
        name.setValidationRegex("[a-z]+");
        request.setParamValues(new ArrayList<>(Collections.singletonList(name)));
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("api.param.validation.failed"));
        }
        Assert.assertTrue("nothing ran", harness.debugHooks.isEmpty());
        name.setValue("abc");
        harness.dataSource.byId = DataSources.h2(4264L, "h2-validation", "1", "jdbc:h2:mem:assignmentValidation;MODE=MySQL;DB_CLOSE_DELAY=-1");
        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(harness.dataSource.byId.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(harness.dataSource.byId.getId(), org.apache.commons.lang3.tuple.Pair.of((Object) harness.dataSource.byId, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            harness.service.debugExecute(request, response().response);
            Assert.assertEquals("the passing value reaches the run", 1, harness.debugHooks.size());
        } finally {
            datasourceMap.remove(harness.dataSource.byId.getId());
            h2.close();
        }
    }
    /** D5: the catalog carries the shared functions the registry holds, broken ones left out, with their id for the link. */
    @Test
    public void completionsCarryTheSharedFunctionsOfTheRegistry() {
        List<com.cs.persistence.entity.ScriptFunctionEntity> rows = new ArrayList<>();
        rows.add(com.cs.persistence.entity.ScriptFunctionEntity.builder().id(7L).name("double").description("doubles")
                .returnType("Integer").parameters("[{\"name\":\"n\",\"type\":\"LONG\",\"required\":true}]").script("return n * 2").enabled(true).build());
        rows.add(com.cs.persistence.entity.ScriptFunctionEntity.builder().id(8L).name("broken").parameters("[]")
                .script("return System.exit(0)").enabled(true).build());
        com.cs.core.exec.module.ScriptFunctionRegistry registry = new com.cs.core.exec.module.ScriptFunctionRegistry(() -> rows);
        ApiAssignmentService service = new ApiAssignmentService();
        DataTaskTestSupport.setField(service, "functionRegistry", registry);
        ScriptCompletionCatalog catalog = service.completions();
        Assert.assertEquals("only the callable one", 1, catalog.getFunctions().size());
        com.cs.core.dto.ScriptFunctionDoc doc = catalog.getFunctions().get(0);
        Assert.assertEquals(Long.valueOf(7), doc.getId());
        Assert.assertEquals("double", doc.getName());
        Assert.assertEquals("Integer", doc.getReturns());
        Assert.assertEquals(1, doc.getParameters().size());
        Assert.assertEquals("n", doc.getParameters().get(0).getName());
        // without a registry: an empty list, never null
        ScriptCompletionCatalog plain = new ApiAssignmentService().completions();
        Assert.assertNotNull(plain.getFunctions());
        Assert.assertTrue(plain.getFunctions().isEmpty());
        // fn is a module of the catalog, so the flat list offers its methods like any module's
        Assert.assertTrue(plain.getModules().stream().anyMatch(module -> "fn".equals(module.getName())));
        Assert.assertTrue(plain.getItems().stream().anyMatch(item -> item.getValue().startsWith("fn.names(")));
    }

    /** C2: the catalog carries the chain objects of db.table, their self-typed methods rendered as the chain. */
    @Test
    public void completionsCarryTheChainObjectsOfTheTableDsl() {
        ScriptCompletionCatalog catalog = new ApiAssignmentService().completions();
        Assert.assertNotNull(catalog.getChains());
        List<String> chainNames = new ArrayList<>();
        for (ScriptModuleDoc chain : catalog.getChains()) {
            chainNames.add(chain.getName());
        }
        Assert.assertEquals(Arrays.asList("DbWhere", "DbTable"), chainNames);
        ScriptModuleDoc where = catalog.getChains().get(0);
        ScriptMethodDoc eq = where.getMethods().stream().filter(m -> m.getName().equals("eq") && m.getParams().size() == 2).findFirst().get();
        Assert.assertEquals("DbWhere", eq.getReturns());
        Assert.assertEquals(2, eq.getParams().size());
        // the parameter names are the @Comment keys (a message source would resolve them; this test has none)
        Assert.assertEquals("comment.param.column", eq.getParams().get(0).getName());
        Assert.assertEquals("comment.param.paramValue", eq.getParams().get(1).getName());
        Assert.assertTrue(eq.getDoc(), eq.getDoc().length() > 0);
        // the boolean overload is listed on its own
        Assert.assertTrue(where.getMethods().stream().anyMatch(m -> m.getName().equals("eq") && m.getParams().size() == 3));
        ScriptModuleDoc table = catalog.getChains().get(1);
        ScriptMethodDoc selectOne = table.getMethods().stream().filter(m -> m.getName().equals("selectOne")).findFirst().get();
        Assert.assertEquals("Map<String, Object>", selectOne.getReturns());
        ScriptMethodDoc whereMethod = table.getMethods().stream().filter(m -> m.getName().equals("where")).findFirst().get();
        Assert.assertEquals("DbWhere.where is inherited by DbTable; the override answers the table", "DbTable", whereMethod.getReturns());
        // the chains are not modules: the flat list did not grow by them
        Assert.assertFalse(catalog.getItems().stream().anyMatch(item -> "DbWhere".equals(item.getMeta()) || (item.getCaption() != null && item.getCaption().startsWith("DbWhere."))));
    }

    @Test
    public void completionsCarryTheModulesAsStructuredDocuments() {
        ScriptCompletionCatalog catalog = new ApiAssignmentService().completions();

        Assert.assertEquals("the snippets on their own",
                com.cs.core.exec.engine.impl.ScriptExecutorService.syntax.size(), catalog.getSnippets().size());
        ScriptModuleDoc db = catalog.getModules().stream()
                .filter(module -> "db".equals(module.getName())).findFirst().orElseThrow(AssertionError::new);
        ScriptMethodDoc selectAll = db.getMethods().stream()
                .filter(method -> "selectAll".equals(method.getName())).findFirst().orElseThrow(AssertionError::new);
        Assert.assertTrue("the return type keeps its generics: " + selectAll.getReturns(),
                selectAll.getReturns().startsWith("List<Map<String, Object>>"));
        // without a Spring container the i18n lookup degrades to the key itself, as for the flat list
        Assert.assertEquals("comment.db.selectAll", selectAll.getDoc());
        Assert.assertEquals("String comment.param.sqlOrXml",
                selectAll.getParams().get(0).getType() + " " + selectAll.getParams().get(0).getName());
        // the flat list is derived from the structured one: every documented method has its template
        Assert.assertEquals("as many method templates as documented methods",
                catalog.getModules().stream().mapToInt(module -> module.getMethods().size()).sum(),
                catalog.getItems().size() - catalog.getSnippets().size());
        Assert.assertTrue(catalog.getModules().stream().anyMatch(module -> "http".equals(module.getName())));
    }

    @Test
    public void listAllServesDraftsAndOnlineFromTheAssignmentTableAlone() {
        for (Boolean online : Arrays.asList(null, Boolean.TRUE, Boolean.FALSE)) {
            ListHarness harness = wireListService();
            AssignmentSearchRequest request = new AssignmentSearchRequest();
            request.setGroupId(10L);
            request.setModuleId(20L);
            request.setOpen(Boolean.FALSE);
            request.setDollarAllowed(Boolean.TRUE);
            request.setSearchText("demo");
            request.setOnline(online);
            request.setPage(1);
            request.setSize(10);

            PageResult<ApiAssignmentBaseResponse> page;
            try {
                page = harness.service.listAll(request);
            } finally {
                // no mapper ran, so nothing cleared the page PageHelper parked on this thread
                PageHelper.clearPage();
            }

            String state = "online=" + online;
            Assert.assertEquals(state, 1, harness.searched.size());
            Assert.assertEquals(state, online, harness.searched.get(0).online);
            Assert.assertEquals(state, Long.valueOf(10L), harness.searched.get(0).groupId);
            Assert.assertEquals(state, Long.valueOf(20L), harness.searched.get(0).moduleId);
            Assert.assertEquals(state, Boolean.FALSE, harness.searched.get(0).open);
            Assert.assertEquals(state, Boolean.TRUE, harness.searched.get(0).dollarAllowed);
            Assert.assertEquals(state, "demo", harness.searched.get(0).searchText);
            // the flag filters one source; it never turns into a read of the online snapshot table
            Assert.assertEquals(state, 0, harness.onlineTableQueries);
            Assert.assertEquals(state, 1, page.getData().size());
            Assert.assertTrue(state, page.getData().get(0).getStatus());
            Assert.assertEquals(state, Integer.valueOf(3), page.getData().get(0).getVersion());
        }
    }

    @Test
    public void assignmentSearchRendersTheOnlineFlagAsATriStateFilter() throws Exception {
        String script = com.cs.persistence.mapper.ApiAssignmentMapper.class
                .getMethod("searchAll", Long.class, Long.class, Boolean.class, Boolean.class,
                        String.class, Boolean.class)
                .getAnnotation(org.apache.ibatis.annotations.Select.class).value()[0];
        org.apache.ibatis.scripting.xmltags.XMLLanguageDriver driver =
                new org.apache.ibatis.scripting.xmltags.XMLLanguageDriver();
        org.apache.ibatis.session.Configuration configuration = new org.apache.ibatis.session.Configuration();

        String both = renderAssignmentSearch(driver, configuration, script, null);
        Assert.assertFalse(both, both.contains("api_online"));
        String onlineOnly = renderAssignmentSearch(driver, configuration, script, Boolean.TRUE);
        Assert.assertTrue(onlineOnly, onlineOnly.contains("and exists (select 1 from datapoly_api_online"));
        Assert.assertFalse(onlineOnly, onlineOnly.contains("not exists"));
        String draftsOnly = renderAssignmentSearch(driver, configuration, script, Boolean.FALSE);
        Assert.assertTrue(draftsOnly, draftsOnly.contains("and not exists (select 1 from datapoly_api_online"));
    }

    @Test
    public void assignmentSearchRendersDollarAllowedAsAnOptionalFilter() throws Exception {
        String script = com.cs.persistence.mapper.ApiAssignmentMapper.class
                .getMethod("searchAll", Long.class, Long.class, Boolean.class, Boolean.class,
                        String.class, Boolean.class)
                .getAnnotation(org.apache.ibatis.annotations.Select.class).value()[0];
        org.apache.ibatis.scripting.xmltags.XMLLanguageDriver driver =
                new org.apache.ibatis.scripting.xmltags.XMLLanguageDriver();
        org.apache.ibatis.session.Configuration configuration = new org.apache.ibatis.session.Configuration();

        String unfiltered = renderAssignmentSearch(driver, configuration, script, null, null);
        Assert.assertFalse(unfiltered, unfiltered.contains("dollar_allowed"));
        String enabled = renderAssignmentSearch(driver, configuration, script, null, Boolean.TRUE);
        Assert.assertTrue(enabled, enabled.contains("and a.dollar_allowed = ?"));
        String disabled = renderAssignmentSearch(driver, configuration, script, null, Boolean.FALSE);
        Assert.assertTrue(disabled, disabled.contains("and a.dollar_allowed = ?"));
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // searchContent (A6)
    /////////////////////////////////////////////////////////////////////////////////////

    /** A6: the content search over the context table — the hit's line and snippet, the online flag, the engine filter. */
    @Test
    public void searchContentAnswersEachMatchingContextWithItsFirstLineAndSnippet() {
        Harness harness = new Harness();
        ApiAssignmentEntity orderApi = ApiAssignments.stored(11L);
        orderApi.setName("order-detail");
        orderApi.setPath("/order/detail");
        orderApi.setEngine(ExecuteEngineEnum.SCRIPT);
        ApiAssignmentEntity sqlApi = ApiAssignments.stored(12L);
        sqlApi.setName("raw-sql");
        sqlApi.setPath("raw/sql");
        sqlApi.setEngine(ExecuteEngineEnum.SQL);
        harness.assignment.byIds = Arrays.asList(orderApi, sqlApi);
        harness.online.filterOnlineList = Collections.singletonList(new ApiIdVersion(11L, 77L, 3));
        harness.context.hits = Arrays.asList(
                new ApiContextEntity("def n = 1\n// the balance check\ndef balance = db.selectInt('select 1')\nreturn balance"),
                new ApiContextEntity("select * from t where balance > 0"));
        harness.context.hits.get(0).setApiId(11L);
        harness.context.hits.get(1).setApiId(12L);

        ApiContentSearchRequest request = new ApiContentSearchRequest();
        request.setKeyword("balance");
        List<ApiContentSearchResponse> hits = harness.service.searchContent(request);

        Assert.assertEquals("%balance%", harness.context.lastPattern);
        Assert.assertNull("no engine named: none sent", harness.context.lastEngine);
        Assert.assertEquals(2, hits.size());
        Assert.assertEquals(Long.valueOf(11L), hits.get(0).getApiId());
        Assert.assertEquals("order-detail", hits.get(0).getName());
        Assert.assertEquals("the line is 1-based and counts the comment line", 2, hits.get(0).getLine());
        Assert.assertEquals("the line trimmed", "// the balance check", hits.get(0).getSnippet());
        Assert.assertEquals(ExecuteEngineEnum.SCRIPT, hits.get(0).getEngine());
        Assert.assertEquals(Boolean.TRUE, hits.get(0).getOnline());
        Assert.assertEquals(Long.valueOf(77L), hits.get(0).getCommitId());
        Assert.assertEquals("raw-sql", hits.get(1).getName());
        Assert.assertEquals(1, hits.get(1).getLine());
        Assert.assertEquals(Boolean.FALSE, hits.get(1).getOnline());

        // the engine filter reaches the mapper; an API with no matching context is absent
        request.setEngine(ExecuteEngineEnum.SQL);
        harness.context.hits = Collections.singletonList(harness.context.hits.get(1));
        hits = harness.service.searchContent(request);
        Assert.assertEquals("SQL", harness.context.lastEngine);
        Assert.assertEquals(1, hits.size());
        Assert.assertEquals("raw-sql", hits.get(0).getName());

        // a context whose assignment is gone is not a hit
        harness.context.hits = Collections.singletonList(new ApiContextEntity("balance"));
        harness.context.hits.get(0).setApiId(99L);
        Assert.assertTrue(harness.service.searchContent(request).isEmpty());

        // nothing matches: empty, and no lookup ran
        harness.context.hits = Collections.emptyList();
        Assert.assertTrue(harness.service.searchContent(request).isEmpty());
    }

    @Test
    public void searchContentRefusesABlankOrOversizedKeyword() {
        Harness harness = new Harness();
        ApiContentSearchRequest request = new ApiContentSearchRequest();
        request.setKeyword("   ");
        try {
            harness.service.searchContent(request);
            Assert.fail("a blank keyword must be refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        StringBuilder longKeyword = new StringBuilder();
        for (int i = 0; i < ApiContentSearchRequest.MAX_KEYWORD_LENGTH + 1; i++) {
            longKeyword.append('x');
        }
        request.setKeyword(longKeyword.toString());
        try {
            harness.service.searchContent(request);
            Assert.fail("an oversized keyword must be refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertNull("no query ran", harness.context.lastPattern);
        // the keyword is trimmed before it is searched
        request.setKeyword("  balance  ");
        harness.service.searchContent(request);
        Assert.assertEquals("%balance%", harness.context.lastPattern);
    }

    /** The LIKE pattern takes the keyword's wildcards literally, with the escape both databases read the same way. */
    @Test
    public void likePatternEscapesTheWildcardsAndTheEscapeItself() {
        Assert.assertEquals(Character.valueOf('!'), Character.valueOf(ApiAssignmentService.LIKE_ESCAPE));
        Assert.assertEquals("%!%%", ApiAssignmentService.likePattern("%"));
        Assert.assertEquals("%!_%", ApiAssignmentService.likePattern("_"));
        Assert.assertEquals("%!!%", ApiAssignmentService.likePattern("!"));
        Assert.assertEquals("%100!%%", ApiAssignmentService.likePattern("100%"));
        Assert.assertEquals("%a!_b!%c!!%", ApiAssignmentService.likePattern("a_b%c!"));
        Assert.assertEquals("%balance%", ApiAssignmentService.likePattern("balance"));
    }

    /** The mapper statement: the LIKE with its ESCAPE, the engine filter only when one is given. */
    @Test
    public void contentSearchRendersTheEscapeAndTheOptionalEngineFilter() throws Exception {
        String script = com.cs.persistence.mapper.ApiContextMapper.class
                .getMethod("searchByContent", String.class, String.class)
                .getAnnotation(org.apache.ibatis.annotations.Select.class).value()[0];
        org.apache.ibatis.scripting.xmltags.XMLLanguageDriver driver =
                new org.apache.ibatis.scripting.xmltags.XMLLanguageDriver();
        org.apache.ibatis.session.Configuration configuration = new org.apache.ibatis.session.Configuration();
        Map<String, Object> params = new HashMap<>();
        params.put("pattern", "%x%");
        params.put("engine", null);
        String every = driver.createSqlSource(configuration, script, Map.class).getBoundSql(params).getSql()
                .toLowerCase().replaceAll("\\s+", " ");
        Assert.assertTrue(every, every.contains("like ? escape '!'"));
        Assert.assertFalse(every, every.contains("a.engine"));
        params.put("engine", "SCRIPT");
        String scripts = driver.createSqlSource(configuration, script, Map.class).getBoundSql(params).getSql()
                .toLowerCase().replaceAll("\\s+", " ");
        Assert.assertTrue(scripts, scripts.contains("and a.engine = ?"));
        Assert.assertTrue("the join keeps a context without its assignment out", scripts.contains("join datapoly_api_assignment a on a.id = c.api_id"));
    }

    @Test
    public void snippetCutsTheFirstMatchingLineToEightyCharactersAndFallsBackToTheFirstNonEmptyLine() {
        int[] line = {0};
        StringBuilder text = new StringBuilder("\n");
        for (int i = 0; i < 100; i++) {
            text.append('x');
        }
        text.append(" needle\r\nlast");
        String snippet = ApiAssignmentService.snippet(text.toString(), "needle", line);
        Assert.assertEquals(2, line[0]);
        Assert.assertEquals(80, snippet.length());
        Assert.assertTrue(snippet, snippet.startsWith("xxxx"));
        // a collation match the text does not contain: the first non-empty line stands in, and the line is real
        line[0] = 0;
        Assert.assertEquals("head", ApiAssignmentService.snippet("\n  head  \nbody", "NEEDLE", line));
        Assert.assertEquals(2, line[0]);
        // an empty text
        Assert.assertEquals("", ApiAssignmentService.snippet("", "x", line));
        Assert.assertEquals(0, line[0]);
    }
    /////////////////////////////////////////////////////////////////////////////////////
    // createAssignment
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void createAssignmentRequiresPathAndMethod() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withPath(" ");
        try {
            harness.service.createAssignment(request);
            Assert.fail("blank path must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(harness.assignment.inserted.isEmpty());
    }

    @Test
    public void createAssignmentRejectsDuplicateUniqueKey() {
        Harness harness = new Harness();
        harness.assignment.byUk = ApiAssignments.stored(5L);
        try {
            harness.service.createAssignment(validCreateRequest());
            Assert.fail("duplicate method+path must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, e.getCode());
        }
    }

    @Test
    public void createAssignmentRejectsBodyParamOnGet() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withMethod(HttpMethodEnum.GET);
        com.cs.common.dto.ItemParam bodyParam = new com.cs.common.dto.ItemParam();
        bodyParam.setName("body");
        bodyParam.setType(ParamTypeEnum.STRING);
        bodyParam.setLocation(ParamLocationEnum.REQUEST_BODY);
        request.setParams(new ArrayList<>(Collections.singletonList(bodyParam)));
        try {
            harness.service.createAssignment(request);
            Assert.fail("GET with body param must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentRejectsInvalidItemParam() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validCreateRequest();
        com.cs.common.dto.ItemParam unnamed = new com.cs.common.dto.ItemParam();
        unnamed.setName(" ");
        request.setParams(new ArrayList<>(Collections.singletonList(unnamed)));
        try {
            harness.service.createAssignment(request);
            Assert.fail("blank param name must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentRejectsInvalidOutputParam() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validCreateRequest();
        com.cs.common.dto.OutParam output = new com.cs.common.dto.OutParam();
        output.setName(" ");
        request.setOutputs(new ArrayList<>(Collections.singletonList(output)));
        try {
            harness.service.createAssignment(request);
            Assert.fail("blank output name must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentRejectsUnknownDatasource() {
        Harness harness = new Harness();
        harness.dataSource.byId = null;
        try {
            harness.service.createAssignment(validCreateRequest());
            Assert.fail("missing datasource must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }

        ApiAssignments.SaveRequest nullDs = ApiAssignments.saveRequest().withDatasourceId(null);
        try {
            harness.service.createAssignment(nullDs);
            Assert.fail("null datasource must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentRequiresContextList() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withContextList(Collections.emptyList());
        try {
            harness.service.createAssignment(request);
            Assert.fail("empty context list must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentGraphqlRequiresSingleContext() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validGraphqlRequest();
        request.setContextList(Arrays.asList(VALID_SDL, VALID_SDL));
        try {
            harness.service.createAssignment(request);
            Assert.fail("two SDL documents must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentGraphqlRequiresPost() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validGraphqlRequest();
        request.setMethod(HttpMethodEnum.GET);
        try {
            harness.service.createAssignment(request);
            Assert.fail("non-POST graphql must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentGraphqlRejectsInvalidSdl() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validGraphqlRequest();
        request.setContextList(Collections.singletonList("type Query { broken"));
        try {
            harness.service.createAssignment(request);
            Assert.fail("invalid SDL must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentGraphqlReplacesParamsWithFixedQueryAndVariables() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validGraphqlRequest();
        com.cs.common.dto.ItemParam custom = new com.cs.common.dto.ItemParam();
        custom.setName("custom");
        custom.setType(ParamTypeEnum.STRING);
        custom.setLocation(ParamLocationEnum.REQUEST_FORM);
        request.setParams(new ArrayList<>(Collections.singletonList(custom)));

        Long id = harness.service.createAssignment(request);

        Assert.assertNotNull(id);
        Assert.assertEquals(1, harness.assignment.inserted.size());
        List<com.cs.common.dto.ItemParam> params = harness.assignment.inserted.get(0).getParams();
        Assert.assertEquals(2, params.size());
        Assert.assertEquals("query", params.get(0).getName());
        Assert.assertEquals(ParamTypeEnum.STRING, params.get(0).getType());
        Assert.assertEquals(ParamLocationEnum.REQUEST_BODY, params.get(0).getLocation());
        Assert.assertEquals(Boolean.TRUE, params.get(0).getRequired());
        Assert.assertEquals("variables", params.get(1).getName());
        Assert.assertEquals(ParamTypeEnum.OBJECT, params.get(1).getType());
        Assert.assertEquals(Boolean.FALSE, params.get(1).getRequired());
    }

    @Test
    public void createAssignmentAutoCacheRequiresPositiveExpireSeconds() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest()
                .withCacheKeyType(CacheKeyTypeEnum.AUTO)
                .withCacheExpireSeconds(0L);
        try {
            harness.service.createAssignment(request);
            Assert.fail("cache without expire seconds must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }

        request.setCacheExpireSeconds(null);
        try {
            harness.service.createAssignment(request);
            Assert.fail("null cache expire seconds must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentSpelCacheRequiresExpression() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest()
                .withCacheKeyType(CacheKeyTypeEnum.SPEL)
                .withCacheExpireSeconds(60L)
                .withCacheKeyExpr(" ");
        try {
            harness.service.createAssignment(request);
            Assert.fail("SPEL cache without expression must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void createAssignmentAutoCacheDropsExpressionAndKeepsExpire() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest()
                .withCacheKeyType(CacheKeyTypeEnum.AUTO)
                .withCacheExpireSeconds(120L)
                .withCacheKeyExpr("#{stray}");

        harness.service.createAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.inserted.get(0);
        Assert.assertEquals(CacheKeyTypeEnum.AUTO, saved.getCacheKeyType());
        Assert.assertNull("AUTO derives its key, a submitted expression must not persist", saved.getCacheKeyExpr());
        Assert.assertEquals(Long.valueOf(120L), saved.getCacheExpireSeconds());
    }

    @Test
    public void createAssignmentWithoutCacheZeroesExpireAndExpression() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest()
                .withCacheKeyType(null)
                .withCacheExpireSeconds(999L)
                .withCacheKeyExpr("#{stray}");

        Long id = harness.service.createAssignment(request);

        Assert.assertNotNull(id);
        ApiAssignmentEntity saved = harness.assignment.inserted.get(0);
        Assert.assertEquals(CacheKeyTypeEnum.NONE, saved.getCacheKeyType());
        Assert.assertNull(saved.getCacheKeyExpr());
        Assert.assertEquals(Long.valueOf(0L), saved.getCacheExpireSeconds());
    }

    @Test
    public void createAssignmentSpelKeepsExpression() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest()
                .withCacheKeyType(CacheKeyTypeEnum.SPEL)
                .withCacheExpireSeconds(60L)
                .withCacheKeyExpr("#user.id");

        harness.service.createAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.inserted.get(0);
        Assert.assertEquals("#user.id", saved.getCacheKeyExpr());
        Assert.assertEquals(Long.valueOf(60L), saved.getCacheExpireSeconds());
    }

    @Test
    public void createAssignmentStripsLeadingSlashesAppliesDefaultsAndMapsFields() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validCreateRequest();
        request.setPath("//demo");
        request.setOpen(null);
        request.setAlarm(null);
        request.setFlowStatus(null);
        request.setNamingStrategy(null);
        request.setCacheKeyType(null);
        request.setContextList(Arrays.asList("select 1", " "));
        request.setFormatMap(new ArrayList<>(Collections.singletonList(
                DataTypeFormatMapValue.builder().key(DataTypeFormatEnum.DATE).value("yyyy-MM-dd").build())));

        Long id = harness.service.createAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.inserted.get(0);
        Assert.assertEquals(id, saved.getId());
        Assert.assertEquals("demo", saved.getPath());
        Assert.assertEquals(Boolean.FALSE, saved.getOpen());
        Assert.assertEquals(Boolean.FALSE, saved.getAlarm());
        Assert.assertEquals(Boolean.FALSE, saved.getFlowStatus());
        Assert.assertEquals(NamingStrategyEnum.CAMEL_CASE, saved.getNamingStrategy());
        Assert.assertEquals(CacheKeyTypeEnum.NONE, saved.getCacheKeyType());
        Assert.assertEquals(1, saved.getContextList().size());
        Assert.assertEquals("select 1", saved.getContextList().get(0).getSqlText());
        Assert.assertEquals(Collections.singletonMap(DataTypeFormatEnum.DATE, "yyyy-MM-dd"), saved.getResponseFormat());
        Assert.assertEquals(Long.valueOf(2L), saved.getDatasourceId());
        Assert.assertEquals(HttpMethodEnum.POST, saved.getMethod());
    }

    @Test
    public void createAssignmentAcceptsQueryParamsAndOutputsOnGet() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withMethod(HttpMethodEnum.GET);
        com.cs.common.dto.ItemParam queryParam = new com.cs.common.dto.ItemParam();
        queryParam.setName("id");
        queryParam.setType(ParamTypeEnum.LONG);
        queryParam.setLocation(ParamLocationEnum.REQUEST_FORM);
        request.setParams(new ArrayList<>(Collections.singletonList(queryParam)));
        com.cs.common.dto.OutParam output = new com.cs.common.dto.OutParam();
        output.setName("count");
        output.setType(ParamTypeEnum.LONG);
        request.setOutputs(new ArrayList<>(Collections.singletonList(output)));

        harness.service.createAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.inserted.get(0);
        assertEquals(1, saved.getParams().size());
        assertEquals("id", saved.getParams().get(0).getName());
        assertEquals(1, saved.getOutputs().size());
        assertEquals("count", saved.getOutputs().get(0).getName());
    }

    @Test
    public void createAssignmentMergesDuplicateFormatKeysFirstWins() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validCreateRequest();
        request.setFormatMap(new ArrayList<>(Arrays.asList(
                DataTypeFormatMapValue.builder().key(DataTypeFormatEnum.DATE).value("yyyy-MM-dd").build(),
                DataTypeFormatMapValue.builder().key(DataTypeFormatEnum.DATE).value("yyyy/MM/dd").build())));

        harness.service.createAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.inserted.get(0);
        assertEquals("duplicate format keys keep the first value",
                Collections.singletonMap(DataTypeFormatEnum.DATE, "yyyy-MM-dd"), saved.getResponseFormat());
    }

    /**
     * Per-interface ${} switch (default off): SQL containing ${} must be refused unless the interface explicitly
     * opts in. SCRIPT stays outside this SQL/GraphQL check — in Groovy, ${x} inside single quotes is text.
     */
    @Test
    public void createAssignmentDoesNotRejectDollarSyntaxOnTheScriptEngine() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withEngine(ExecuteEngineEnum.SCRIPT);
        String script = "return db.selectOne('select ${x} from t')";
        request.setContextList(Collections.singletonList(script));

        Long id = harness.service.createAssignment(request);

        // SCRIPT is outside the SQL ${} check altogether: in Groovy, ${x} inside single quotes is text
        Assert.assertNotNull(id);
        assertEquals(1, harness.assignment.inserted.size());
        assertEquals("stored verbatim", script,
                harness.assignment.inserted.get(0).getContextList().get(0).getSqlText());
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // SCRIPT engine: the script is compiled, under the sandbox, at save / update / publish time
    /////////////////////////////////////////////////////////////////////////////////////

    /** A script that does not compile is refused at save, with the parser's position and reason in the message. */
    @Test
    public void createAssignmentRejectsAScriptThatDoesNotCompile() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withEngine(ExecuteEngineEnum.SCRIPT);
        request.setContextList(Collections.singletonList("def a = 1\nreturn a b"));
        try {
            BundleMessages.in(Locale.US, () -> harness.service.createAssignment(request));
            Assert.fail("a script that does not compile must be rejected at save");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue("the message carries the line and the reason: " + e.getMessage(),
                    e.getMessage().startsWith("Invalid script: line 2, column "));
        }
        Assert.assertTrue("a rejected request must not be inserted", harness.assignment.inserted.isEmpty());
    }

    /** A script the sandbox refuses is refused at save as well, in every bundle: not at its first online call. */
    @Test
    public void createAssignmentRejectsAScriptTheSandboxRefuses() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withEngine(ExecuteEngineEnum.SCRIPT);
        request.setContextList(Collections.singletonList("def a = 1\nreturn System.exit(0)"));
        try {
            BundleMessages.in(Locale.US, () -> harness.service.createAssignment(request));
            Assert.fail("a script the sandbox refuses must be rejected at save");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue("the message carries line, column and reason: " + e.getMessage(),
                    e.getMessage().startsWith("Invalid script: line 2, column 8: Script sandbox rejected "));
        }
        try {
            BundleMessages.in(Locale.SIMPLIFIED_CHINESE, () -> harness.service.createAssignment(request));
            Assert.fail("a script the sandbox refuses must be rejected at save");
        } catch (CommonException e) {
            Assert.assertTrue("the Chinese bundle reads the same: " + e.getMessage(),
                    e.getMessage().startsWith("脚本无效：第 2 行第 8 列：Script sandbox rejected "));
        }
        Assert.assertTrue(harness.assignment.inserted.isEmpty());
    }

    @Test
    public void createAssignmentStoresACompilingScriptVerbatim() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withEngine(ExecuteEngineEnum.SCRIPT);
        String script = "def rows = db.selectAll('select 1')\nreturn rows";
        request.setContextList(Collections.singletonList(script));

        harness.service.createAssignment(request);

        assertEquals(1, harness.assignment.inserted.size());
        assertEquals(script, harness.assignment.inserted.get(0).getContextList().get(0).getSqlText());
    }

    /** The per-API script timeout: stored as given, null meaning the global one; out of range is refused. */
    @Test
    public void createAssignmentStoresTheScriptTimeoutAndRefusesItOutOfRange() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withEngine(ExecuteEngineEnum.SCRIPT);
        request.setContextList(Collections.singletonList("return 1"));
        request.setScriptTimeoutSeconds(5L);
        harness.service.createAssignment(request);
        Assert.assertEquals(Long.valueOf(5L), harness.assignment.inserted.get(0).getScriptTimeoutSeconds());

        for (long outOfRange : new long[]{0L, -1L, 86401L}) {
            request.setScriptTimeoutSeconds(outOfRange);
            try {
                harness.service.createAssignment(request);
                Assert.fail("a script timeout out of range must be refused: " + outOfRange);
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
        Assert.assertEquals("a refused request must not be inserted", 1, harness.assignment.inserted.size());
    }

    /** The update replaces the whole row: a timeout the request leaves out clears the stored one, back to the global. */
    @Test
    public void updateAssignmentClearsTheScriptTimeoutTheRequestLeavesOut() {
        Harness harness = new Harness();
        ApiAssignmentEntity stored = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        stored.setScriptTimeoutSeconds(5L);
        harness.assignment.byId = stored;
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withEngine(ExecuteEngineEnum.SCRIPT);
        request.setContextList(Collections.singletonList("return 1"));

        harness.service.updateAssignment(request);

        assertEquals(1, harness.assignment.updated.size());
        Assert.assertNull(harness.assignment.updated.get(0).getScriptTimeoutSeconds());
    }

    @Test
    public void createAssignmentRejectsDollarSubstitutionByDefault() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withOpen(false);
        String sql = "select * from t where name = '${name}'";
        request.setContextList(Collections.singletonList(sql));

        try {
            harness.service.createAssignment(request);
            Assert.fail("SQL containing ${} must be rejected while the switch is off");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue("a rejected request must not be inserted", harness.assignment.inserted.isEmpty());
    }

    @Test
    public void createAssignmentAllowsDollarSubstitutionWhenOptedIn() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withOpen(false);
        String sql = "select * from t where name = '${name}'";
        request.setContextList(Collections.singletonList(sql));
        request.setDollarAllowed(Boolean.TRUE);

        Long id = harness.service.createAssignment(request);

        Assert.assertNotNull(id);
        assertEquals(1, harness.assignment.inserted.size());
        assertEquals(Boolean.TRUE, harness.assignment.inserted.get(0).getDollarAllowed());
        assertEquals(sql, harness.assignment.inserted.get(0).getContextList().get(0).getSqlText());
    }

    @Test
    public void createAssignmentStoresDollarAllowedOffByDefault() {
        Harness harness = new Harness();

        harness.service.createAssignment(validCreateRequest());

        assertEquals(1, harness.assignment.inserted.size());
        assertEquals(Boolean.FALSE, harness.assignment.inserted.get(0).getDollarAllowed());
    }

    @Test
    public void createAssignmentAllowsDollarSubstitutionOnOpenApisWhenOptedIn() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withOpen(true);
        String sql = "select * from t where name = '${name}'";
        request.setContextList(Collections.singletonList(sql));
        request.setDollarAllowed(Boolean.TRUE);

        Long id = harness.service.createAssignment(request);

        // public API: saving succeeds when opted in; the open-API rejection is the execution time's job
        Assert.assertNotNull(id);
        Assert.assertEquals(1, harness.assignment.inserted.size());
        assertEquals(sql, harness.assignment.inserted.get(0).getContextList().get(0).getSqlText());
        assertEquals(Boolean.TRUE, harness.assignment.inserted.get(0).getDollarAllowed());
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // updateAssignment (validation beyond what the wireUpdateService tests cover)
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void updateAssignmentRequiresExistingRow() {
        Harness harness = new Harness();
        harness.assignment.byId = null;
        try {
            harness.service.updateAssignment(validUpdateRequest());
            Assert.fail("missing assignment must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    @Test
    public void updateAssignmentRejectsPathChange() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/other");
        try {
            harness.service.updateAssignment(validUpdateRequest());
            Assert.fail("path change must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentRejectsDollarSubstitutionByDefault() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest();
        request.setContextList(Collections.singletonList("select * from t where name = '${name}'"));
        try {
            harness.service.updateAssignment(request);
            Assert.fail("SQL containing ${} must be rejected while the switch is off");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(harness.assignment.updated.isEmpty());
    }

    /**
     * The update is a whole-row replacement: a script that no longer compiles cannot be saved over, so an API
     * with a broken script has to be fixed in the script before anything else about it can be edited.
     */
    @Test
    public void updateAssignmentRejectsAScriptThatDoesNotCompile() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withEngine(ExecuteEngineEnum.SCRIPT);
        request.setContextList(Collections.singletonList("return 'x'.class"));
        try {
            harness.service.updateAssignment(request);
            Assert.fail("a script the sandbox refuses must be rejected at update");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(harness.assignment.updated.isEmpty());

        request.setContextList(Collections.singletonList("return 1"));
        harness.service.updateAssignment(request);
        assertEquals(1, harness.assignment.updated.size());
    }

    @Test
    public void updateAssignmentAllowsDollarSubstitutionWhenOptedIn() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest();
        request.setContextList(Collections.singletonList("select * from t where name = '${name}'"));
        request.setDollarAllowed(Boolean.TRUE);

        harness.service.updateAssignment(request);

        assertEquals(1, harness.assignment.updated.size());
        assertEquals(Boolean.TRUE, harness.assignment.updated.get(0).getDollarAllowed());
    }

    @Test
    public void updateAssignmentRequiresContextList() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withContextList(Collections.emptyList());
        try {
            harness.service.updateAssignment(request);
            Assert.fail("empty context list must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentRejectsUnknownDatasource() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        harness.dataSource.byId = null;
        try {
            harness.service.updateAssignment(validUpdateRequest());
            Assert.fail("missing datasource must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentRejectsCacheWithoutExpire() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest()
                .withCacheKeyType(CacheKeyTypeEnum.AUTO)
                .withCacheExpireSeconds(0L);
        try {
            harness.service.updateAssignment(request);
            Assert.fail("cache without expire seconds must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentRequiresPathAndMethod() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withPath("");
        try {
            harness.service.updateAssignment(request);
            Assert.fail("blank path must be rejected on update");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentRejectsBodyParamOnGet() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignmentSaveRequest request = validUpdateRequest();
        com.cs.common.dto.ItemParam bodyParam = new com.cs.common.dto.ItemParam();
        bodyParam.setName("body");
        bodyParam.setType(ParamTypeEnum.STRING);
        bodyParam.setLocation(ParamLocationEnum.REQUEST_BODY);
        request.setParams(new ArrayList<>(Collections.singletonList(bodyParam)));
        try {
            harness.service.updateAssignment(request);
            Assert.fail("GET with body param must be rejected on update");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentAcceptsValidParamsOutputsAndCacheConfig() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignmentSaveRequest request = validUpdateRequest();
        com.cs.common.dto.ItemParam queryParam = new com.cs.common.dto.ItemParam();
        queryParam.setName("id");
        queryParam.setType(ParamTypeEnum.LONG);
        queryParam.setLocation(ParamLocationEnum.REQUEST_FORM);
        request.setParams(new ArrayList<>(Collections.singletonList(queryParam)));
        com.cs.common.dto.OutParam output = new com.cs.common.dto.OutParam();
        output.setName("count");
        output.setType(ParamTypeEnum.LONG);
        request.setOutputs(new ArrayList<>(Collections.singletonList(output)));
        request.setCacheKeyType(CacheKeyTypeEnum.SPEL);
        request.setCacheExpireSeconds(60L);
        request.setCacheKeyExpr("#id");
        request.setFormatMap(new ArrayList<>(Arrays.asList(
                DataTypeFormatMapValue.builder().key(DataTypeFormatEnum.DATE).value("yyyy-MM-dd").build(),
                DataTypeFormatMapValue.builder().key(DataTypeFormatEnum.DATE).value("yyyy/MM/dd").build())));

        harness.service.updateAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.updated.get(0);
        assertEquals(CacheKeyTypeEnum.SPEL, saved.getCacheKeyType());
        assertEquals("#id", saved.getCacheKeyExpr());
        assertEquals(Long.valueOf(60L), saved.getCacheExpireSeconds());
        assertEquals(1, saved.getParams().size());
        assertEquals(1, saved.getOutputs().size());
        assertEquals(Collections.singletonMap(DataTypeFormatEnum.DATE, "yyyy-MM-dd"), saved.getResponseFormat());
    }

    @Test
    public void updateAssignmentSpelCacheRequiresExpression() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest()
                .withCacheKeyType(CacheKeyTypeEnum.SPEL)
                .withCacheExpireSeconds(60L)
                .withCacheKeyExpr("");
        try {
            harness.service.updateAssignment(request);
            Assert.fail("SPEL cache without expression must be rejected on update");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentAutoCacheDropsExpression() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest()
                .withCacheKeyType(CacheKeyTypeEnum.AUTO)
                .withCacheExpireSeconds(60L)
                .withCacheKeyExpr("#{stray}");

        harness.service.updateAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.updated.get(0);
        Assert.assertNull("AUTO derives its key, the stray expression must not persist", saved.getCacheKeyExpr());
        Assert.assertEquals(CacheKeyTypeEnum.AUTO, saved.getCacheKeyType());
    }

    @Test
    public void updateAssignmentClearsTheStoredExpressionWhenTheCacheStopsUsingIt() {
        // The row carries an expression from an earlier SPEL configuration. Under the NOT_NULL update
        // strategy a null field is left out of the SET clause, so clearing it takes a column that is
        // written unconditionally — without it the old expression outlived the switch meant to retire it.
        ApiAssignmentEntity exists = ApiAssignmentEntity.builder()
                .id(1L).method(HttpMethodEnum.GET).path("/demo")
                .cacheKeyType(CacheKeyTypeEnum.SPEL).cacheKeyExpr("#user.id").cacheExpireSeconds(60L).build();

        // switched to AUTO: the submitted expression is dropped, and the stored one with it
        UpdateHarness auto = wireUpdateService(exists);
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest()
                .withCacheKeyType(CacheKeyTypeEnum.AUTO)
                .withCacheExpireSeconds(120L)
                .withCacheKeyExpr("#{stray}");
        auto.service.updateAssignment(request);
        Assert.assertNull("the stored expression must not outlive the switch to AUTO", auto.stored.getCacheKeyExpr());
        Assert.assertEquals(CacheKeyTypeEnum.AUTO, auto.stored.getCacheKeyType());
        Assert.assertEquals(Long.valueOf(120L), auto.stored.getCacheExpireSeconds());

        // the cache switched off altogether clears it as well
        UpdateHarness none = wireUpdateService(exists);
        none.service.updateAssignment(validUpdateRequest());
        Assert.assertNull(none.stored.getCacheKeyExpr());
        Assert.assertEquals(CacheKeyTypeEnum.NONE, none.stored.getCacheKeyType());
        Assert.assertEquals(Long.valueOf(0L), none.stored.getCacheExpireSeconds());
    }

    @Test
    public void updateAssignmentClearsTheDescriptionTheRequestLeavesNull() {
        // full replacement for the columns annotated ALWAYS (description, cache_key_expr): the editor
        // posts every field, so a null there means "emptied" and must reach the column — under the
        // NOT_NULL strategy the old text outlived the save that was meant to remove it
        ApiAssignmentEntity exists = ApiAssignmentEntity.builder()
                .id(1L).method(HttpMethodEnum.GET).path("/demo").description("kept").build();
        UpdateHarness harness = wireUpdateService(exists);
        Assert.assertNull("the request carries no description", validUpdateRequest().getDescription());

        harness.service.updateAssignment(validUpdateRequest());

        Assert.assertNull("the stored description is cleared", harness.stored.getDescription());
        Assert.assertEquals("demo", harness.stored.getName());
    }

    @Test
    public void revertVersionRestoresTheSnapshotsCacheExpressionState() {
        // the other update caller hands over a whole row too: a snapshot without an expression clears
        // the one the current row has, which is exactly what reverting to that version means
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignmentEntity.builder().id(1L).method(HttpMethodEnum.GET).path("/demo")
                .cacheKeyType(CacheKeyTypeEnum.SPEL).cacheKeyExpr("#user.id").build();
        harness.versionCommit.byCommitId = VersionCommitEntity.builder()
                .id(100L).bizId(1L).version(2)
                .content(JsonUtils.toJsonString(assignmentEntityWithFullState())).build();

        harness.service.revertVersion(1L, 100L);

        Assert.assertNull(harness.assignment.stored.getCacheKeyExpr());
    }

    @Test
    public void updateAssignmentGraphqlValidatesSdl() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.POST, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest()
                .withMethod(HttpMethodEnum.POST)
                .withEngine(ExecuteEngineEnum.GRAPHQL)
                .withContextList(Collections.singletonList("type Query {"));
        try {
            harness.service.updateAssignment(request);
            Assert.fail("invalid SDL must be rejected on update");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentGraphqlReplacesParamsOnValidSdl() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.POST, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest()
                .withMethod(HttpMethodEnum.POST)
                .withEngine(ExecuteEngineEnum.GRAPHQL)
                .withContextList(Collections.singletonList(VALID_SDL));

        harness.service.updateAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.updated.get(0);
        assertEquals("a valid SDL update stores the fixed query/variables params",
                2, saved.getParams().size());
        assertEquals("query", saved.getParams().get(0).getName());
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // detail / delete
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void detailAssignmentMissingThrows() {
        Harness harness = new Harness();
        harness.assignment.byId = null;
        try {
            harness.service.detailAssignment(1L);
            Assert.fail("missing assignment must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    @Test
    public void detailAssignmentOnlineCarriesStatusVersionAndCommit() {
        Harness harness = new Harness();
        harness.assignment.byId = assignmentEntityWithFullState();
        harness.online.filterOnlineSingle = ApiIdVersion.builder().apiId(1L).commitId(9L).version(5).build();

        ApiAssignmentDetailResponse detail = harness.service.detailAssignment(1L);

        Assert.assertTrue(detail.getStatus());
        Assert.assertEquals(Integer.valueOf(5), detail.getVersion());
        Assert.assertEquals(Long.valueOf(9L), detail.getCommitId());
        Assert.assertEquals(1, detail.getSqlList().size());
        Assert.assertEquals("select 1", detail.getSqlList().get(0).getSqlText());
        Assert.assertEquals(1, detail.getFormatMap().size());
        Assert.assertEquals(DataTypeFormatEnum.DATE, detail.getFormatMap().get(0).getKey());
        Assert.assertNotNull(detail.getFormatMap().get(0).getRemark());
    }

    @Test
    public void detailAssignmentReturnsDollarAllowedField() {
        Harness harness = new Harness();
        ApiAssignmentEntity entity = assignmentEntityWithFullState();
        entity.setDollarAllowed(Boolean.TRUE);
        harness.assignment.byId = entity;
        harness.online.filterOnlineSingle = null;

        Assert.assertEquals(Boolean.TRUE, harness.service.detailAssignment(1L).getDollarAllowed());
    }

    @Test
    public void detailAssignmentOfflineHasNoVersion() {
        Harness harness = new Harness();
        harness.assignment.byId = assignmentEntityWithFullState();
        harness.online.filterOnlineSingle = null;

        ApiAssignmentDetailResponse detail = harness.service.detailAssignment(1L);

        Assert.assertFalse(detail.getStatus());
        Assert.assertNull(detail.getVersion());
        Assert.assertNull(detail.getCommitId());
    }

    @Test
    public void deleteAssignmentMissingIsNoOp() {
        Harness harness = new Harness();
        harness.assignment.byId = null;
        harness.service.deleteAssignment(1L);
        Assert.assertTrue(harness.assignment.deleted.isEmpty());
    }

    @Test
    public void deleteAssignmentOnlineIsRejected() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L);
        harness.online.byApiId = ApiAssignments.stored(1L);
        try {
            harness.service.deleteAssignment(1L);
            Assert.fail("online assignment must not be deletable");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_ALREADY_USED, e.getCode());
        }
        Assert.assertTrue(harness.assignment.deleted.isEmpty());
    }

    @Test
    public void deleteAssignmentRemovesOfflineRow() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L);
        harness.service.deleteAssignment(1L);
        Assert.assertEquals(Collections.singletonList(1L), harness.assignment.deleted);
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // publish / deploy / retire
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void publishRequiresExistingAssignment() {
        Harness harness = new Harness();
        harness.assignment.byId = null;
        AssignmentPublishRequest request = new AssignmentPublishRequest();
        request.setId(1L);
        try {
            harness.service.publish(request);
            Assert.fail("missing assignment must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    /**
     * DATAPOLY_VERSION_COMMIT.description is varchar(256): a longer text is refused as an argument error
     * before any write, the same on the HTTP path and through the admin MCP tool, which applies no
     * Bean Validation of its own.
     */
    @Test
    public void publishRefusesADescriptionLongerThanTheColumn() {
        Harness harness = new Harness();
        harness.assignment.byId = assignmentEntityWithFullState();
        AssignmentPublishRequest request = new AssignmentPublishRequest();
        request.setId(1L);
        request.setDescription(String.join("", Collections.nCopies(257, "x")));
        try {
            harness.service.publish(request);
            Assert.fail("a description past the column width must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertEquals(0, harness.versionCommit.created.size());

        request.setDescription(String.join("", Collections.nCopies(256, "x")));
        harness.service.publish(request);
        Assert.assertEquals(1, harness.versionCommit.created.size());
    }

    @Test
    public void publishStoresCurrentStateAsNewVersion() {
        Harness harness = new Harness();
        harness.assignment.byId = assignmentEntityWithFullState();
        AssignmentPublishRequest request = new AssignmentPublishRequest();
        request.setId(1L);
        request.setDescription("first release");

        harness.service.publish(request);

        Assert.assertEquals(1, harness.versionCommit.created.size());
        Object[] call = harness.versionCommit.created.get(0);
        Assert.assertEquals(1L, call[0]);
        Assert.assertEquals("first release", call[1]);
        String content = (String) call[2];
        Assert.assertTrue("snapshot must embed the assignment state", content.contains("\"name\":\"demo\""));
    }

    @Test
    public void publishRejectsDollarSubstitutionWhileSwitchOff() {
        Harness harness = new Harness();
        ApiAssignmentEntity entity = assignmentEntityWithFullState();
        entity.setDollarAllowed(Boolean.FALSE);
        entity.setContextList(new ArrayList<>(Collections.singletonList(
                new ApiContextEntity("select * from t where name = '${name}'"))));
        harness.assignment.byId = entity;
        AssignmentPublishRequest request = new AssignmentPublishRequest();
        request.setId(1L);

        try {
            harness.service.publish(request);
            Assert.fail("a version carrying ${} needs the interface switch on");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        assertEquals(0, harness.versionCommit.created.size());
    }

    /** The editor's check is the save path's check: the same diagnostics, as an answer instead of a refusal. */
    @Test
    public void validateScriptReportsWhatTheSavePathRefuses() {
        Harness harness = new Harness();

        ScriptValidateResponse refused = harness.service.validateScript("def a = 1\nreturn System.exit(0)");
        Assert.assertFalse(refused.isOk());
        Assert.assertEquals(1, refused.getDiagnostics().size());
        ScriptDiagnostic diagnostic = refused.getDiagnostics().get(0);
        Assert.assertEquals(2, diagnostic.getLine());
        Assert.assertEquals(8, diagnostic.getColumn());
        Assert.assertTrue(diagnostic.isSandbox());
        Assert.assertTrue(diagnostic.getMessage(), diagnostic.getMessage().startsWith("Script sandbox rejected "));

        ScriptValidateResponse accepted = harness.service.validateScript("return db.selectOne('select 1')");
        Assert.assertTrue(accepted.isOk());
        Assert.assertTrue(accepted.getDiagnostics().isEmpty());

        // a script over the length limit (F2) is refused the same way: one diagnostic naming the size and the limit,
        // before the parser — the text would compile
        StringBuilder tooLong = new StringBuilder("return '");
        for (int i = 0; i < 65536 - "return ''".length(); i++) {
            tooLong.append('a');
        }
        ScriptValidateResponse oversized = harness.service.validateScript(tooLong.append("'").toString());
        Assert.assertFalse(oversized.isOk());
        Assert.assertEquals(1, oversized.getDiagnostics().size());
        Assert.assertEquals(0, oversized.getDiagnostics().get(0).getLine());
        Assert.assertTrue(oversized.getDiagnostics().get(0).getMessage(),
                oversized.getDiagnostics().get(0).getMessage().contains("65536"));
    }

    /** A version is never cut from a script that does not compile: publish refuses it before any write. */
    @Test
    public void publishRejectsAScriptThatDoesNotCompile() {
        Harness harness = new Harness();
        ApiAssignmentEntity entity = assignmentEntityWithFullState();
        entity.setEngine(ExecuteEngineEnum.SCRIPT);
        entity.setContextList(new ArrayList<>(Collections.singletonList(new ApiContextEntity("def a = 1\nreturn a b"))));
        harness.assignment.byId = entity;
        AssignmentPublishRequest request = new AssignmentPublishRequest();
        request.setId(1L);
        try {
            harness.service.publish(request);
            Assert.fail("a script that does not compile must be rejected at publish");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        assertEquals(0, harness.versionCommit.created.size());

        entity.setContextList(new ArrayList<>(Collections.singletonList(new ApiContextEntity("return 1"))));
        harness.service.publish(request);
        assertEquals(1, harness.versionCommit.created.size());
    }

    /** F4: the post script is compiled at publish like the SCRIPT engine's own script, whatever wrote the row. */
    @Test
    public void publishRejectsAPostScriptThatDoesNotCompile() {
        Harness harness = new Harness();
        ApiAssignmentEntity entity = assignmentEntityWithFullState();
        entity.setEngine(ExecuteEngineEnum.SQL);
        entity.setContextList(new ArrayList<>(Collections.singletonList(new ApiContextEntity("select 1"))));
        entity.setPostScript("return System.exit(0)");
        harness.assignment.byId = entity;
        AssignmentPublishRequest request = new AssignmentPublishRequest();
        request.setId(1L);
        try {
            harness.service.publish(request);
            Assert.fail("a post script the sandbox refuses must be rejected at publish");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("api.script.invalid"));
        }
        assertEquals(0, harness.versionCommit.created.size());

        entity.setPostScript("return result");
        harness.service.publish(request);
        assertEquals(1, harness.versionCommit.created.size());
    }
    @Test
    public void publishAllowsDollarSubstitutionWhenOptedIn() {
        Harness harness = new Harness();
        ApiAssignmentEntity entity = assignmentEntityWithFullState();
        entity.setDollarAllowed(Boolean.TRUE);
        entity.setContextList(new ArrayList<>(Collections.singletonList(
                new ApiContextEntity("select * from t where name = '${name}'"))));
        harness.assignment.byId = entity;
        AssignmentPublishRequest request = new AssignmentPublishRequest();
        request.setId(1L);

        harness.service.publish(request);

        assertEquals(1, harness.versionCommit.created.size());
    }

    @Test
    public void deployRequiresExistingAssignment() {
        Harness harness = new Harness();
        harness.assignment.byId = null;
        try {
            harness.service.deployAssignment(1L, 100L);
            Assert.fail("missing assignment must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    @Test
    public void deployRejectsMissingAndForeignCommits() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L);

        harness.versionCommit.byCommitId = null;
        try {
            harness.service.deployAssignment(1L, 100L);
            Assert.fail("missing commit must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }

        harness.versionCommit.byCommitId = VersionCommitEntity.builder()
                .id(100L).bizId(2L).version(1).content("{}").build();
        try {
            harness.service.deployAssignment(1L, 100L);
            Assert.fail("foreign commit must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(harness.online.upserted.isEmpty());
    }

    @Test
    public void deployUsesExplicitCommitContentAndWritesOnlineRow() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L);
        ApiAssignmentEntity snapshot = assignmentEntityWithFullState();
        snapshot.setFlowStatus(true);
        harness.versionCommit.byCommitId = VersionCommitEntity.builder()
                .id(100L).bizId(1L).version(4).description("v4")
                .content(JsonUtils.toJsonString(snapshot)).build();

        harness.service.deployAssignment(1L, 100L);

        Assert.assertEquals(1, harness.online.upserted.size());
        ApiOnlineEntity online = harness.online.upserted.get(0);
        Assert.assertEquals("demo", online.getName());
        Assert.assertEquals(HttpMethodEnum.POST, online.getMethod());
        Assert.assertEquals("demo", online.getPath());
        Assert.assertEquals(Long.valueOf(1L), online.getApiId());
        Assert.assertEquals(Long.valueOf(10L), online.getGroupId());
        Assert.assertEquals(Long.valueOf(20L), online.getModuleId());
        Assert.assertEquals(Long.valueOf(2L), online.getDatasourceId());
        Assert.assertEquals(Boolean.TRUE, online.getOpen());
        Assert.assertEquals(Boolean.TRUE, online.getFlowStatus());
        Assert.assertEquals(Long.valueOf(100L), online.getCommitId());
        Assert.assertEquals(Integer.valueOf(4), online.getVersion());
        Assert.assertTrue(online.getContent().contains("\"name\":\"demo\""));
        Assert.assertEquals("explicit commit lookup should have run once", 1, harness.versionCommit.byCommitIdCalls);
    }

    @Test
    public void deployWithoutCommitFallsBackToLatestVersion() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L);
        harness.assignment.byId.setMethod(HttpMethodEnum.GET);
        harness.assignment.byId.setPath("/latest");
        ApiAssignmentEntity snapshot = assignmentEntityWithFullState();
        harness.versionCommit.latest = VersionCommitEntity.builder()
                .id(200L).bizId(1L).version(7).content(JsonUtils.toJsonString(snapshot)).build();

        harness.service.deployAssignment(1L, null);

        Assert.assertEquals(1, harness.online.upserted.size());
        Assert.assertEquals(Long.valueOf(200L), harness.online.upserted.get(0).getCommitId());
        Assert.assertEquals("explicit commit lookup must not run when commitId is absent",
                0, harness.versionCommit.byCommitIdCalls);
    }

    @Test
    public void retireRemovesOnlineRowOnlyWhenAssignmentExists() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L);
        harness.service.retireAssignment(1L);
        Assert.assertEquals(Collections.singletonList(1L), harness.online.deletedByApiId);

        Harness missing = new Harness();
        missing.assignment.byId = null;
        missing.service.retireAssignment(2L);
        Assert.assertTrue(missing.online.deletedByApiId.isEmpty());
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // updateGroup
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void updateGroupRequiresExistingGroup() {
        Harness harness = new Harness();
        harness.group.byId = null;
        try {
            harness.service.updateGroup(5L, Collections.singletonList(1L));
            Assert.fail("missing group must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
        try {
            harness.service.updateGroup(null, Collections.singletonList(1L));
            Assert.fail("null group must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    @Test
    public void updateGroupResetsAndReassignsBothTables() {
        Harness harness = new Harness();
        List<Long> ids = Arrays.asList(1L, 2L);

        harness.service.updateGroup(5L, ids);

        Assert.assertEquals(Collections.singletonList(5L), harness.assignment.resetGroups);
        Assert.assertEquals(Collections.singletonList(5L), harness.online.resetGroups);
        Assert.assertEquals(1, harness.assignment.groupUpdates.size());
        Assert.assertArrayEquals(new Object[]{5L, ids}, harness.assignment.groupUpdates.get(0));
        Assert.assertEquals(1, harness.online.groupUpdates.size());
        Assert.assertArrayEquals(new Object[]{5L, ids}, harness.online.groupUpdates.get(0));
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // online search
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void searchMapsModuleGroupNamesAndOnlineStatus() {
        Harness harness = new Harness();
        harness.module.all = Collections.singletonList(ApiModuleEntity.builder().id(20L).name("orders").build());
        harness.group.all = Collections.singletonList(ApiGroupEntity.builder().id(10L).name("core").build());
        harness.online.searchResult = Collections.singletonList(ApiAssignmentEntity.builder()
                .id(1L).name("demo").method(HttpMethodEnum.GET).path("demo")
                .moduleId(20L).groupId(10L).build());
        harness.online.filterOnlineList = new ArrayList<>(Arrays.asList(
                ApiIdVersion.builder().apiId(1L).commitId(100L).version(3).build(),
                ApiIdVersion.builder().apiId(1L).commitId(999L).version(8).build()));
        ApiOnlineSearchRequest request = new ApiOnlineSearchRequest();
        request.setModuleIds(Collections.singletonList(20L));
        request.setSearchText("dem");
        ((EntitySearchRequest) request).setPage(1);
        ((EntitySearchRequest) request).setSize(10);

        PageResult<ApiAssignmentBaseResponse> page;
        try {
            page = harness.service.search(request);
        } finally {
            PageHelper.clearPage();
        }

        Assert.assertEquals(1, harness.online.onlineSearchCalls.size());
        Object[] call = harness.online.onlineSearchCalls.get(0);
        Assert.assertNull(call[0]);
        Assert.assertEquals(Collections.singletonList(20L), call[1]);
        Assert.assertNull(call[2]);
        Assert.assertEquals("dem", call[3]);

        Assert.assertEquals(1, page.getData().size());
        ApiAssignmentBaseResponse row = page.getData().get(0);
        Assert.assertEquals("orders", row.getModuleName());
        Assert.assertEquals("core", row.getGroupName());
        Assert.assertEquals("/api/demo", row.getPath());
        Assert.assertTrue(row.getStatus());
        Assert.assertEquals(Long.valueOf(100L), row.getCommitId());
        Assert.assertEquals(Integer.valueOf(3), row.getVersion());
    }

    @Test
    public void listAllResolvesDuplicateOnlineRowsFirstWins() {
        Harness harness = new Harness();
        harness.assignment.searchResult = Collections.singletonList(ApiAssignmentEntity.builder()
                .id(1L).name("demo").method(HttpMethodEnum.GET).path("demo").build());
        harness.online.filterOnlineList = new ArrayList<>(Arrays.asList(
                ApiIdVersion.builder().apiId(1L).commitId(100L).version(3).build(),
                ApiIdVersion.builder().apiId(1L).commitId(777L).version(9).build()));
        AssignmentSearchRequest request = new AssignmentSearchRequest();
        request.setPage(1);
        request.setSize(10);

        PageResult<ApiAssignmentBaseResponse> page;
        try {
            page = harness.service.listAll(request);
        } finally {
            PageHelper.clearPage();
        }

        ApiAssignmentBaseResponse row = page.getData().get(0);
        assertTrue(row.getStatus());
        assertEquals("duplicate online rows keep the first version", Integer.valueOf(3), row.getVersion());
        assertEquals(Long.valueOf(100L), row.getCommitId());
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // version browsing
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void listVersionsRequiresAssignment() {
        Harness harness = new Harness();
        harness.assignment.byId = null;
        try {
            harness.service.listVersions(1L);
            Assert.fail("missing assignment must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    @Test
    public void listVersionsMarksTheOnlineCommit() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        harness.versionCommit.versions = new ArrayList<>(Arrays.asList(
                VersionCommitEntity.builder().id(101L).bizId(1L).version(2).description("v2").build(),
                VersionCommitEntity.builder().id(100L).bizId(1L).version(1).description("v1").build()));
        harness.online.commitIdByUk = 101L;

        List<VersionCommitResponse> versions = harness.service.listVersions(1L);

        Assert.assertEquals(2, versions.size());
        Assert.assertEquals(Long.valueOf(101L), versions.get(0).getCommitId());
        Assert.assertTrue("the deployed commit is the online one", versions.get(0).getOnline());
        Assert.assertFalse(versions.get(1).getOnline());
        Assert.assertEquals(Long.valueOf(1L), versions.get(0).getApiId());
        Assert.assertEquals("v2", versions.get(0).getDescription());
    }

    @Test
    public void showVersionRendersSnapshotDetailAndOnlineState() {
        Harness harness = new Harness();
        ApiAssignmentEntity snapshot = assignmentEntityWithFullState();
        harness.versionCommit.byCommitId = VersionCommitEntity.builder()
                .id(100L).bizId(1L).version(3).description("v3")
                .content(JsonUtils.toJsonString(snapshot)).build();
        harness.online.filterOnlineSingle = ApiIdVersion.builder().apiId(1L).commitId(100L).version(3).build();
        harness.online.commitIdByUk = 100L;

        VersionDetailResponse response = harness.service.showVersion(100L);

        Assert.assertEquals(Long.valueOf(100L), response.getCommitId());
        Assert.assertEquals(Integer.valueOf(3), response.getVersion());
        Assert.assertNotNull(response.getDetail());
        Assert.assertTrue("the version the API serves right now is online", response.getOnline());
        Assert.assertEquals("demo", response.getDetail().getName());
        Assert.assertEquals("select 1", response.getDetail().getSqlList().get(0).getSqlText());
        Assert.assertEquals(1, response.getDetail().getFormatMap().size());

        // the API is deployed (another version is being served): an older version is not online for that
        harness.online.commitIdByUk = 99L;
        Assert.assertFalse("a historical version of a deployed API is not online",
                harness.service.showVersion(100L).getOnline());
    }

    /**
     * Stored paths carry no leading slash. The duplicate lookup used to read the raw request path while
     * the insert used the stripped one: "/dup" passed the lookup and then hit the unique key as a 500. And
     * an update that sent the stored path back with a leading slash was refused as a path change.
     */
    @Test
    public void createAndUpdateReadOneNormalizedPath() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validCreateRequest();
        request.setPath("/orders/query");
        harness.service.createAssignment(request);
        Assert.assertEquals("orders/query", harness.assignment.lastUkPath);
        Assert.assertEquals("orders/query", harness.assignment.inserted.get(0).getPath());

        harness.assignment.byUk = ApiAssignments.stored(5L, request.getMethod(), "orders/query");
        request.setPath("//orders/query");
        try {
            harness.service.createAssignment(request);
            Assert.fail("the duplicate must be found through the normalized path");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_ALREADY_EXISTS, e.getCode());
        }

        harness.assignment.byId = ApiAssignments.stored(7L, HttpMethodEnum.GET, "orders/query");
        ApiAssignmentSaveRequest update = validUpdateRequest();
        update.setId(7L);
        update.setMethod(HttpMethodEnum.GET);
        update.setPath("/orders/query");
        harness.service.updateAssignment(update);
        Assert.assertEquals("the update compares the same spelling on both sides", 1, harness.assignment.updated.size());

        ApiAssignmentSaveRequest bare = validUpdateRequest();
        bare.setId(7L);
        bare.setMethod(HttpMethodEnum.GET);
        bare.setPath("///");
        try {
            harness.service.updateAssignment(bare);
            Assert.fail("a path of nothing but slashes is no path");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void revertVersionRestoresSnapshotOntoTheAssignment() {
        Harness harness = new Harness();
        ApiAssignmentEntity snapshot = assignmentEntityWithFullState();
        snapshot.setId(999L);
        harness.versionCommit.byCommitId = VersionCommitEntity.builder()
                .id(100L).bizId(1L).version(2).content(JsonUtils.toJsonString(snapshot)).build();

        harness.service.revertVersion(1L, 100L);

        Assert.assertEquals(1, harness.assignment.updated.size());
        ApiAssignmentEntity restored = harness.assignment.updated.get(0);
        Assert.assertEquals("rollback targets the current assignment id", Long.valueOf(1L), restored.getId());
        Assert.assertEquals("demo", restored.getName());
        Assert.assertEquals("select 1", restored.getContextList().get(0).getSqlText());
    }

    @Test
    public void revertVersionRejectsSnapshotWithDollarSubstitutionWhileSwitchOff() {
        Harness harness = new Harness();
        ApiAssignmentEntity snapshot = assignmentEntityWithFullState();
        snapshot.setId(999L);
        snapshot.setContextList(new ArrayList<>(Collections.singletonList(
                new ApiContextEntity("select * from t where name = '${name}'"))));
        harness.versionCommit.byCommitId = VersionCommitEntity.builder()
                .id(100L).bizId(1L).version(2).content(JsonUtils.toJsonString(snapshot)).build();

        try {
            harness.service.revertVersion(1L, 100L);
            Assert.fail("rolling back to a ${} template needs the interface switch on");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(harness.assignment.updated.isEmpty());
    }

    @Test
    public void revertVersionRestoresOptedInDollarSnapshot() {
        Harness harness = new Harness();
        ApiAssignmentEntity snapshot = assignmentEntityWithFullState();
        snapshot.setId(999L);
        snapshot.setDollarAllowed(Boolean.TRUE);
        snapshot.setContextList(new ArrayList<>(Collections.singletonList(
                new ApiContextEntity("select * from t where name = '${name}'"))));
        harness.versionCommit.byCommitId = VersionCommitEntity.builder()
                .id(100L).bizId(1L).version(2).content(JsonUtils.toJsonString(snapshot)).build();

        harness.service.revertVersion(1L, 100L);

        Assert.assertEquals(1, harness.assignment.updated.size());
        Assert.assertEquals(Boolean.TRUE, harness.assignment.updated.get(0).getDollarAllowed());
    }

    @Test
    public void revertVersionRejectsForeignCommit() {
        Harness harness = new Harness();
        harness.versionCommit.byCommitId = VersionCommitEntity.builder()
                .id(100L).bizId(2L).version(1).content("{}").build();
        try {
            harness.service.revertVersion(1L, 100L);
            Assert.fail("foreign commit must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        Assert.assertTrue(harness.assignment.updated.isEmpty());
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // response format map
    /////////////////////////////////////////////////////////////////////////////////////

    /** Every format key with a value that works at run time, as the editor panel submits them. */
    private static List<DataTypeFormatMapValue> validFormatList() {
        return new ArrayList<>(Arrays.asList(
                formatValue(DataTypeFormatEnum.DATE, "yyyy-MM-dd"),
                formatValue(DataTypeFormatEnum.LOCAL_DATE, "yyyy/MM/dd"),
                formatValue(DataTypeFormatEnum.TIME, "HH:mm:ss"),
                formatValue(DataTypeFormatEnum.LOCAL_DATE_TIME, "yyyy-MM-dd HH:mm:ss"),
                formatValue(DataTypeFormatEnum.TIMESTAMP, "yyyy-MM-dd HH:mm:ss.SSS"),
                formatValue(DataTypeFormatEnum.INSTANT, "yyyy-MM-dd'T'HH:mm:ss'Z'"),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "2"),
                formatValue(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT, "false")));
    }

    private static DataTypeFormatMapValue formatValue(DataTypeFormatEnum key, String value) {
        return DataTypeFormatMapValue.builder().key(key).value(value).build();
    }

    @Test
    public void createAssignmentTreatsAMissingFormatMapAsNoFormats() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withFormatMap(null);

        Assert.assertNotNull(harness.service.createAssignment(request));

        assertTrue(harness.assignment.inserted.get(0).getResponseFormat().isEmpty());
    }

    @Test
    public void updateAssignmentTreatsAMissingFormatMapAsNoFormats() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withFormatMap(null);

        harness.service.updateAssignment(request);

        assertEquals(1, harness.assignment.updated.size());
        assertTrue(harness.assignment.updated.get(0).getResponseFormat().isEmpty());
    }

    @Test
    public void createAssignmentRejectsAFormatTheSerializerCannotCompile() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validCreateRequest();
        request.setFormatMap(new ArrayList<>(Collections.singletonList(
                formatValue(DataTypeFormatEnum.TIMESTAMP, "not a date pattern"))));
        try {
            harness.service.createAssignment(request);
            fail("a pattern that fails on every response must not be saved");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        assertTrue(harness.assignment.inserted.isEmpty());
    }

    @Test
    public void updateAssignmentRejectsAFormatTheSerializerCannotCompile() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignmentSaveRequest request = validUpdateRequest();
        request.setFormatMap(new ArrayList<>(Collections.singletonList(
                formatValue(DataTypeFormatEnum.LOCAL_DATE, "b"))));
        try {
            harness.service.updateAssignment(request);
            fail("a pattern that fails on every response must not be saved");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        assertTrue(harness.assignment.updated.isEmpty());
    }

    /** Every value here fails while a response is being written; nothing accepted may fail there. */
    @Test
    public void validateFormatMapRejectsOnlyWhatCannotWorkAtRuntime() {
        Object[][] invalid = {
                // java.sql flavors: SimpleDateFormat.compilePattern in serialize()
                {DataTypeFormatEnum.DATE, "not a date pattern"},
                {DataTypeFormatEnum.TIME, "TT"},
                {DataTypeFormatEnum.TIMESTAMP, "yyyy-MM-dd QQ"},
                // java.time flavors: DateTimeFormatter.ofPattern in serialize()
                {DataTypeFormatEnum.LOCAL_DATE, "b"},
                {DataTypeFormatEnum.LOCAL_DATE_TIME, "HH:mm:ss'"},
                {DataTypeFormatEnum.INSTANT, "b"},
                // NumberValueSerializer: BigDecimal.setScale builds a number carrying that many digits on every
                // response — long before an int-sized scale it dies with an OutOfMemoryError or an ArithmeticException
                {DataTypeFormatEnum.BIG_DECIMAL, "1001"},
                {DataTypeFormatEnum.BIG_DECIMAL, "-1001"},
                {DataTypeFormatEnum.BIG_DECIMAL, "2147483647"},
                {DataTypeFormatEnum.BIG_DECIMAL, "-2147483648"},
        };
        for (Object[] pair : invalid) {
            DataTypeFormatEnum key = (DataTypeFormatEnum) pair[0];
            String value = (String) pair[1];
            try {
                ApiAssignmentService.validateFormatMap(Collections.singletonList(formatValue(key, value)));
                fail(key + "=[" + value + "] must be rejected");
            } catch (CommonException e) {
                assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
    }

    @Test
    public void validateFormatMapAcceptsWhatTheRuntimeAccepts() {
        // the full working set, blanks (every serializer falls back to its default), null entries and
        // the system-response switch in any spelling: "false" means data only, anything else the envelope
        ApiAssignmentService.validateFormatMap(validFormatList());
        ApiAssignmentService.validateFormatMap(null);
        ApiAssignmentService.validateFormatMap(new ArrayList<>(Arrays.asList(
                formatValue(DataTypeFormatEnum.DATE, ""),
                formatValue(DataTypeFormatEnum.LOCAL_DATE, "  "),
                formatValue(DataTypeFormatEnum.TIME, null),
                // the scale goes through NumberUtils.toInt(value, 6): text that does not parse is the default
                // scale and a negative one is legal (it rounds away digits) — both work at run time
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, ""),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "0"),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "+3"),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "-1"),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "1.5"),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "abc"),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "2147483648"),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "1000"),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, "-1000"),
                formatValue(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT, "TRUE"),
                formatValue(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT, "yes"),
                formatValue(null, "ignored"),
                null)));
    }

    /** A format entry with a key but no value: it used to be an NPE on save — a 500 — not a saved empty format. */
    @Test
    public void createAssignmentStoresANullFormatValueAsTheEmptyString() {
        Harness harness = new Harness();
        ApiAssignmentSaveRequest request = validCreateRequest();
        request.setFormatMap(new ArrayList<>(Collections.singletonList(
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, null))));

        harness.service.createAssignment(request);

        assertEquals(1, harness.assignment.inserted.size());
        assertEquals("", harness.assignment.inserted.get(0).getResponseFormat().get(DataTypeFormatEnum.BIG_DECIMAL));
    }

    @Test
    public void updateAssignmentStoresANullFormatValueAsTheEmptyString() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignmentSaveRequest request = validUpdateRequest();
        request.setFormatMap(new ArrayList<>(Collections.singletonList(
                formatValue(DataTypeFormatEnum.DATE, null))));

        harness.service.updateAssignment(request);

        assertEquals(1, harness.assignment.updated.size());
        assertEquals("", harness.assignment.updated.get(0).getResponseFormat().get(DataTypeFormatEnum.DATE));
    }

    /** The empty format is what the editor submits for "default": the serializer reads a blank as no format. */
    @Test
    public void anEmptyStoredFormatKeepsTheDatabasePrecision() {
        Map<DataTypeFormatEnum, String> formats = new EnumMap<>(DataTypeFormatEnum.class);
        formats.put(DataTypeFormatEnum.BIG_DECIMAL, "");

        String json = com.cs.core.util.JacksonUtils.toJsonStr(
                Collections.singletonMap("n", new java.math.BigDecimal("3.14159265")), formats);

        // an empty stored value configures nothing: the database precision is kept (it used to be
        // floored to the built-in scale of 6, "3.14159265" -> 3.141592)
        assertTrue(json, json.contains("\"n\":3.14159265"));
    }

    /** The decimal scale is bounded on both sides, just outside the last values the serializer handles fine. */
    @Test
    public void validateFormatMapBoundsTheDecimalScaleOnBothSides() {
        int bound = ApiAssignmentService.MAX_ABS_DECIMAL_SCALE;
        assertEquals(1000, bound);
        ApiAssignmentService.validateFormatMap(Arrays.asList(
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, String.valueOf(bound)),
                formatValue(DataTypeFormatEnum.BIG_DECIMAL, String.valueOf(-bound))));
        for (String runaway : new String[]{String.valueOf(bound + 1), String.valueOf(-bound - 1)}) {
            try {
                ApiAssignmentService.validateFormatMap(
                        Collections.singletonList(formatValue(DataTypeFormatEnum.BIG_DECIMAL, runaway)));
                fail("scale " + runaway + " must be rejected");
            } catch (CommonException e) {
                assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
    }

    /**
     * Every runtime serializer renders an instant in {@link com.cs.core.util.JacksonUtils#getTimezone()} (Asia/Shanghai
     * without a container), whatever the JVM default zone is; CI runs on UTC. So the {@code java.sql} values are built
     * as the instant of the expected Beijing wall-clock: {@code valueOf(String)} reads it in the default zone, and
     * 12:30 read on a UTC host came out as 20:30.
     */
    @Test
    public void acceptedFormatsReallySerializeWithTheRuntimeSerializers() {
        ApiAssignmentService.validateFormatMap(validFormatList());
        Map<DataTypeFormatEnum, String> formats = new EnumMap<>(DataTypeFormatEnum.class);
        for (DataTypeFormatMapValue item : validFormatList()) {
            formats.put(item.getKey(), item.getValue());
        }
        java.time.ZoneId beijing = java.time.ZoneId.of("Asia/Shanghai");
        java.time.LocalDateTime twelveThirty = java.time.LocalDateTime.of(2026, 11, 1, 12, 30, 0);
        Map<String, Object> row = new LinkedHashMap<>();
        // not java.sql.Date.from: that static is inherited from java.util.Date and returns a java.util.Date,
        // which DateValueSerializer (registered for java.sql.Date) does not handle — it came out as epoch millis
        row.put("d", new java.sql.Date(twelveThirty.toLocalDate().atStartOfDay(beijing).toInstant().toEpochMilli()));
        row.put("ld", java.time.LocalDate.of(2026, 11, 1));
        row.put("t", new java.sql.Time(twelveThirty.toLocalTime().atDate(java.time.LocalDate.EPOCH)
                .atZone(beijing).toInstant().toEpochMilli()));
        row.put("ldt", twelveThirty);
        row.put("ts", java.sql.Timestamp.from(twelveThirty.withNano(123_000_000).atZone(beijing).toInstant()));
        row.put("i", twelveThirty.atZone(beijing).toInstant());
        row.put("n", new java.math.BigDecimal("3.14159265"));

        String json = com.cs.core.util.JacksonUtils.toJsonStr(row, formats);

        Assert.assertTrue(json, json.contains("\"d\":\"2026-11-01\""));
        Assert.assertTrue(json, json.contains("\"ld\":\"2026/11/01\""));
        Assert.assertTrue(json, json.contains("\"t\":\"12:30:00\""));
        Assert.assertTrue(json, json.contains("\"ldt\":\"2026-11-01 12:30:00\""));
        Assert.assertTrue(json, json.contains("\"ts\":\"2026-11-01 12:30:00.123\""));
        Assert.assertTrue(json, json.contains("\"i\":\"2026-11-01T12:30:00Z\""));
        Assert.assertTrue(json, json.contains("\"n\":3.14"));
    }

    @Test
    public void rejectedFormatMessageNamesTheOffendingKeyAndValue() throws Exception {
        Field sourceField = I18nUtils.class.getDeclaredField("messageSource");
        sourceField.setAccessible(true);
        Object previousSource = sourceField.get(null);
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        sourceField.set(null, source);
        LocaleContextHolder.setLocale(Locale.US);
        try {
            try {
                ApiAssignmentService.validateFormatMap(Collections.singletonList(
                        formatValue(DataTypeFormatEnum.TIMESTAMP, "not a date pattern")));
                fail("expected the invalid format to be rejected");
            } catch (CommonException e) {
                assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
                assertEquals("Invalid response format for TIMESTAMP: [not a date pattern]", e.getMessage());
            }
        } finally {
            LocaleContextHolder.resetLocaleContext();
            sourceField.set(null, previousSource);
        }
    }

    @Test
    public void showVersionRejectsAnUnknownCommit() {
        Harness harness = new Harness();
        harness.versionCommit.byCommitId = null;
        try {
            harness.service.showVersion(404L);
            Assert.fail("an unknown commit must answer not-found instead of an NPE");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // debugExecute
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void debugExecuteRejectsAnInvalidFormatBeforeRunningTheSql() throws Exception {
        Harness harness = new Harness();
        ApiDebugExecuteRequest request = debugRequest();
        request.setFormatMap(new ArrayList<>(Collections.singletonList(
                formatValue(DataTypeFormatEnum.LOCAL_DATE_TIME, "b"))));
        RecordingResponse response = response();
        try {
            harness.service.debugExecute(request, response.response);
            fail("the run must stop before the SQL for a format that cannot be serialized");
        } catch (CommonException e) {
            assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        assertTrue("no post-debug hook: execution was never reached", harness.debugHooks.isEmpty());
        assertEquals("nothing is written to the response", "", response.body());
    }

    @Test
    public void debugExecuteWithAMissingFormatMapStillAnswers() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4247L, "h2-no-format", "1", "jdbc:h2:mem:assignmentDebugNoFormat;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(),
                org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            ApiDebugExecuteRequest request = debugRequest();
            request.setFormatMap(null);

            RecordingResponse response = response();
            harness.service.debugExecute(request, response.response);

            Assert.assertEquals(200, response.status());
            Assert.assertTrue("the answer is written although no format was configured",
                    response.body().contains("answer"));
            Assert.assertEquals(1, harness.debugHooks.size());
            Assert.assertTrue(harness.debugHooks.get(0).isSuccess());
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // debugExecute
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void debugExecuteRejectsMissingDatasource() throws Exception {
        Harness harness = new Harness();
        harness.dataSource.byId = null;
        ApiDebugExecuteRequest request = debugRequest();
        request.setDataSourceId(404L);
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail("missing datasource must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS, e.getCode());
        }
    }

    @Test
    public void debugExecuteRejectsBlankParamName() throws Exception {
        Harness harness = new Harness();
        ApiDebugExecuteRequest request = debugRequest();
        ParamValue param = new ParamValue();
        param.setName(" ");
        param.setType(ParamTypeEnum.STRING);
        request.setParamValues(new ArrayList<>(Collections.singletonList(param)));
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail("blank param name must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void debugExecuteRejectsNullParamType() throws Exception {
        Harness harness = new Harness();
        ApiDebugExecuteRequest request = debugRequest();
        ParamValue param = new ParamValue();
        param.setName("p");
        param.setType(null);
        request.setParamValues(new ArrayList<>(Collections.singletonList(param)));
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail("null param type must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void debugExecuteRejectsBlankRequiredParam() throws Exception {
        Harness harness = new Harness();
        ApiDebugExecuteRequest request = debugRequest();
        ParamValue param = new ParamValue();
        param.setName("p");
        param.setType(ParamTypeEnum.STRING);
        param.setRequired(true);
        param.setValue(" ");
        request.setParamValues(new ArrayList<>(Collections.singletonList(param)));
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail("blank required param must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertEquals("api.required.param.empty", e.getMessage());
        }
    }

    @Test
    public void debugExecuteRejectsEmptyRequiredArrayParam() throws Exception {
        Harness harness = new Harness();
        ApiDebugExecuteRequest request = debugRequest();
        ParamValue param = new ParamValue();
        param.setName("ids");
        param.setType(ParamTypeEnum.LONG);
        param.setRequired(true);
        param.setIsArray(true);
        param.setArrayValues(Collections.emptyList());
        request.setParamValues(new ArrayList<>(Collections.singletonList(param)));
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail("empty required array must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            Assert.assertEquals("api.required.param.empty", e.getMessage());
        }
    }

    @Test
    public void debugExecuteRejectsBlankRequiredObjectChild() throws Exception {
        Harness harness = new Harness();
        ApiDebugExecuteRequest request = debugRequest();
        ParamValue param = new ParamValue();
        param.setName("user");
        param.setType(ParamTypeEnum.OBJECT);
        param.setRequired(false);
        ParamValue.BaseParamValue child = new ParamValue.BaseParamValue();
        child.setName("age");
        child.setType(ParamTypeEnum.LONG);
        child.setRequired(true);
        param.setChildren(new ArrayList<>(Collections.singletonList(child)));
        request.setParamValues(new ArrayList<>(Collections.singletonList(param)));
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail("blank required object child must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }

        // a required array-typed child without values is rejected the same way
        ParamValue withArrayChild = new ParamValue();
        withArrayChild.setName("user");
        withArrayChild.setType(ParamTypeEnum.OBJECT);
        ParamValue.BaseParamValue arrayChild = new ParamValue.BaseParamValue();
        arrayChild.setName("ids");
        arrayChild.setType(ParamTypeEnum.LONG);
        arrayChild.setRequired(true);
        arrayChild.setIsArray(true);
        arrayChild.setArrayValues(Collections.emptyList());
        withArrayChild.setChildren(new ArrayList<>(Collections.singletonList(arrayChild)));
        request.setParamValues(new ArrayList<>(Collections.singletonList(withArrayChild)));
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail("empty required array child must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void debugExecuteMapsEveryParamShapeThenReportsEngineFailure() throws Exception {
        Harness harness = new Harness();
        // entity without id: the pool helper rejects it, which lands in the failed-result branch
        // after the whole parameter mapping pipeline has run
        harness.dataSource.byId = DataSourceEntity.builder().name("ds").type(ProductTypeEnum.MYSQL).build();
        ApiDebugExecuteRequest request = debugRequest();
        List<ParamValue> params = new ArrayList<>();

        ParamValue requiredScalar = new ParamValue();
        requiredScalar.setName("req");
        requiredScalar.setType(ParamTypeEnum.STRING);
        requiredScalar.setRequired(true);
        requiredScalar.setValue("v");
        params.add(requiredScalar);

        ParamValue optionalWithDefault = new ParamValue();
        optionalWithDefault.setName("def");
        optionalWithDefault.setType(ParamTypeEnum.LONG);
        optionalWithDefault.setRequired(false);
        optionalWithDefault.setValue(" ");
        optionalWithDefault.setDefaultValue("42");
        params.add(optionalWithDefault);

        ParamValue optionalWithoutValue = new ParamValue();
        optionalWithoutValue.setName("empty");
        optionalWithoutValue.setType(ParamTypeEnum.STRING);
        optionalWithoutValue.setRequired(false);
        params.add(optionalWithoutValue);

        ParamValue arrayScalar = new ParamValue();
        arrayScalar.setName("ids");
        arrayScalar.setType(ParamTypeEnum.LONG);
        arrayScalar.setIsArray(true);
        arrayScalar.setArrayValues(Arrays.asList("1", "2"));
        params.add(arrayScalar);

        ParamValue emptyArrayScalar = new ParamValue();
        emptyArrayScalar.setName("none");
        emptyArrayScalar.setType(ParamTypeEnum.LONG);
        emptyArrayScalar.setIsArray(true);
        emptyArrayScalar.setArrayValues(Collections.emptyList());
        params.add(emptyArrayScalar);

        ParamValue objectParam = new ParamValue();
        objectParam.setName("obj");
        objectParam.setType(ParamTypeEnum.OBJECT);
        objectParam.setRequired(false);
        ParamValue.BaseParamValue scalarChild = new ParamValue.BaseParamValue();
        scalarChild.setName("age");
        scalarChild.setType(ParamTypeEnum.LONG);
        scalarChild.setRequired(false);
        scalarChild.setValue(" ");
        scalarChild.setDefaultValue("18");
        ParamValue.BaseParamValue requiredChild = new ParamValue.BaseParamValue();
        requiredChild.setName("level");
        requiredChild.setType(ParamTypeEnum.LONG);
        requiredChild.setRequired(true);
        requiredChild.setValue("9");
        ParamValue.BaseParamValue valuedChild = new ParamValue.BaseParamValue();
        valuedChild.setName("note");
        valuedChild.setType(ParamTypeEnum.STRING);
        valuedChild.setRequired(false);
        valuedChild.setValue("hi");
        ParamValue.BaseParamValue arrayChild = new ParamValue.BaseParamValue();
        arrayChild.setName("tags");
        arrayChild.setType(ParamTypeEnum.STRING);
        arrayChild.setIsArray(true);
        arrayChild.setArrayValues(Arrays.asList("a", "b"));
        ParamValue.BaseParamValue emptyArrayChild = new ParamValue.BaseParamValue();
        emptyArrayChild.setName("emptyTags");
        emptyArrayChild.setType(ParamTypeEnum.STRING);
        emptyArrayChild.setIsArray(true);
        emptyArrayChild.setArrayValues(Collections.emptyList());
        objectParam.setChildren(new ArrayList<>(
                Arrays.asList(scalarChild, requiredChild, valuedChild, arrayChild, emptyArrayChild)));
        params.add(objectParam);

        ParamValue objectArrayParam = new ParamValue();
        objectArrayParam.setName("objs");
        objectArrayParam.setType(ParamTypeEnum.OBJECT);
        objectArrayParam.setIsArray(true);
        objectArrayParam.setChildren(new ArrayList<>(
                Arrays.asList(scalarChild, requiredChild, arrayChild, emptyArrayChild)));
        params.add(objectArrayParam);

        // object params whose children never arrive map to nothing in the first pass,
        // then the optional-empty pass fills them from their default value
        ParamValue objectWithoutChildren = new ParamValue();
        objectWithoutChildren.setName("bare");
        objectWithoutChildren.setType(ParamTypeEnum.OBJECT);
        objectWithoutChildren.setRequired(false);
        params.add(objectWithoutChildren);

        request.setParamValues(params);
        // duplicate format keys exercise the first-wins merge of the debug response format map
        request.setFormatMap(new ArrayList<>(Arrays.asList(
                DataTypeFormatMapValue.builder().key(DataTypeFormatEnum.DATE).value("yyyy-MM-dd").build(),
                DataTypeFormatMapValue.builder().key(DataTypeFormatEnum.DATE).value("yyyy/MM/dd").build())));

        RecordingResponse response = response();
        harness.service.debugExecute(request, response.response);

        String json = response.body();
        Assert.assertTrue("engine failure must be reported as a failed result",
                json.contains("\"code\"") && json.toLowerCase().contains("datasource entity id"));
        Assert.assertEquals(1, harness.debugHooks.size());
        ApiDebugPostContext context = harness.debugHooks.get(0);
        Assert.assertFalse(context.isSuccess());
        Assert.assertNotNull(context.getErrorMessage());
        Assert.assertTrue(context.getElapsedMs() >= 0);
    }

    @Test
    public void debugExecuteSurfacesValueConversionErrors() throws Exception {
        Harness harness = new Harness();
        ApiDebugExecuteRequest request = debugRequest();
        ParamValue param = new ParamValue();
        param.setName("num");
        param.setType(ParamTypeEnum.LONG);
        param.setRequired(false);
        param.setValue("not-a-number");
        request.setParamValues(new ArrayList<>(Collections.singletonList(param)));
        try {
            harness.service.debugExecute(request, response().response);
            Assert.fail("invalid numeric value must surface a conversion error");
        } catch (RuntimeException e) {
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("[num] value type invalid"));
        }
    }

    /**
     * The script engine rethrows an Error (a StackOverflowError of a runaway recursion) unchanged. A debug run
     * must end in one shape whatever the engine threw: the failed answer names the error and the post-debug
     * hook is told about it — the Error used to escape the service, skip the hook and leave the editor without
     * a ResultEntity. The engine is swapped for one that throws, so no real recursion is needed here.
     */
    @Test
    public void debugExecuteReportsAnErrorFromTheEngineAsAFailedRun() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4249L, "h2-error", "1", "jdbc:h2:mem:assignmentDebugError;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(),
                org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));

        java.util.function.BiFunction<HikariDataSource, ProductTypeEnum, com.cs.core.exec.engine.ApiExecutorEngine> throwingEngine =
                (dataSource, productType) -> new com.cs.core.exec.engine.ApiExecutorEngine() {
                    @Override
                    public void setPrintSqlLog(boolean printSqlLog) {
                    }

                    @Override
                    public List<Object> execute(List<ApiContextEntity> scripts, Map<String, Object> params,
                                                NamingStrategyEnum strategy, boolean dollarSubstitutionAllowed) {
                        throw new StackOverflowError("runaway recursion");
                    }
                };
        Field engineMapField = com.cs.core.exec.engine.ApiExecutorEngineFactory.class.getDeclaredField("engineMap");
        engineMapField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<ExecuteEngineEnum, java.util.function.BiFunction<HikariDataSource, ProductTypeEnum, com.cs.core.exec.engine.ApiExecutorEngine>> engineMap =
                (Map<ExecuteEngineEnum, java.util.function.BiFunction<HikariDataSource, ProductTypeEnum, com.cs.core.exec.engine.ApiExecutorEngine>>)
                        engineMapField.get(null);
        java.util.function.BiFunction<HikariDataSource, ProductTypeEnum, com.cs.core.exec.engine.ApiExecutorEngine> realSqlEngine =
                engineMap.put(ExecuteEngineEnum.SQL, throwingEngine);
        try (Registration ignored = environmentOnly()) {
            ApiDebugExecuteRequest request = debugRequest();
            RecordingResponse response = response();

            harness.service.debugExecute(request, response.response);

            String json = response.body();
            Assert.assertTrue(json, json.contains("StackOverflowError"));
            Assert.assertEquals("the hook must be told about the failed run", 1, harness.debugHooks.size());
            ApiDebugPostContext context = harness.debugHooks.get(0);
            Assert.assertFalse(context.isSuccess());
            Assert.assertTrue(String.valueOf(context.getErrorMessage()),
                    context.getErrorMessage().contains("StackOverflowError"));
        } finally {
            engineMap.put(ExecuteEngineEnum.SQL, realSqlEngine);
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }

    /**
     * A5: a script that fails at run time answers the line it failed on — a closure's frame counts — and the
     * records written before the failure; the editor marks that line. A module's own failure (bad SQL) is placed
     * at the line that called the module — the call frame is the script's.
     */
    @Test
    public void debugExecutePlacesARunTimeFailureOnTheScriptsLine() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4251L, "h2-error-line", "1", "jdbc:h2:mem:assignmentDebugLine;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(), org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            // the failure is on line 5, inside the closure the script passes to each
            ApiDebugExecuteRequest request = debugRequest();
            request.setEngine(ExecuteEngineEnum.SCRIPT);
            // log is a Spring bean the manager registers; this harness has none, so the record before the
            // failure is a db one
            request.setContextList(Collections.singletonList(
                    "def rows = [1, 2, 3]\ndef one = db.selectInt('select 1')\nrows.each { n ->\n  if (n == 2) {\n    throw new IllegalStateException('boom at five')\n  }\n}\nreturn 'never'"));
            RecordingResponse response = response();
            harness.service.debugExecute(request, response.response);

            Assert.assertEquals(200, response.status());
            String json = response.body();
            Assert.assertTrue(json, json.contains("boom at five"));
            Assert.assertTrue("the line inside the closure: " + json, json.contains("\"errorLine\":5"));
            Assert.assertTrue("the records before the failure travel along: " + json, json.contains("select 1"));
            Assert.assertEquals(1, harness.debugHooks.size());
            Assert.assertFalse(harness.debugHooks.get(0).isSuccess());

            // a failure out of a module the script called is placed at the line that called it
            request.setContextList(Collections.singletonList("def n = db.selectInt('select no_such from t')\nreturn n"));
            response = response();
            harness.service.debugExecute(request, response.response);
            json = response.body();
            Assert.assertTrue(json, json.contains("\"errorLine\":1"));

            // a script that succeeds carries no error line at all
            request.setContextList(Collections.singletonList("return 'fine'"));
            response = response();
            harness.service.debugExecute(request, response.response);
            json = response.body();
            Assert.assertTrue(json, json.contains("\"answer\":\"fine\""));
            Assert.assertFalse(json, json.contains("errorLine"));
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }

    /**
     * B2: a debug run into a session feeds the session its steps, SQL and print events and ends it DONE; a
     * session of someone else's, or one that already ran, is refused before anything runs; without a session
     * nothing changes.
     */
    @Test
    public void debugExecuteFeedsTheSessionItIsGivenAndEndsIt() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4261L, "h2-session", "1", "jdbc:h2:mem:assignmentDebugSession;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;
        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(), org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        com.cs.core.exec.debug.DebugSessionRegistry registry = com.cs.core.exec.debug.DebugSessionRegistry.getInstance();
        registry.clear();
        try (Registration ignored = environmentOnly()) {
            com.cs.core.exec.debug.DebugSession session = registry.open("alice");
            ApiDebugExecuteRequest request = debugRequest();
            request.setEngine(ExecuteEngineEnum.SCRIPT);
            request.setDebugSessionId(session.getId());
            request.setContextList(Collections.singletonList(
                    "def n = db.selectInt('select 1')\nreturn n + 1"));
            RecordingResponse response = response();
            harness.service.debugExecute(request, response.response, "alice");

            Assert.assertEquals(200, response.status());
            Assert.assertTrue(response.body(), response.body().contains("\"answer\":2"));
            Assert.assertEquals("the run is over for the session", com.cs.core.exec.debug.DebugSession.State.DONE, session.getState());
            List<String> kinds = new ArrayList<>();
            for (com.cs.core.exec.debug.DebugEvent event : session.snapshot()) {
                kinds.add(event.getKind());
            }
            Assert.assertEquals(Arrays.asList("start", "step", "sql", "step"), kinds.subList(0, 4));
            Assert.assertEquals(com.cs.core.exec.debug.DebugEvent.DONE, kinds.get(kinds.size() - 1));
            Assert.assertEquals("the first step is the first line", 1, session.snapshot().get(1).getLine());
            Assert.assertEquals("select 1", session.snapshot().get(2).getText());
            // the same response shape as without a session: answer, logs, types (and no session fields)
            Assert.assertTrue(response.body(), response.body().contains("\"logs\"") && response.body().contains("\"types\""));
            Assert.assertFalse(response.body(), response.body().contains("sessionId"));

            // a session is for one run: refused like a bad format, before anything runs (an exception, not a
            // failed answer — nothing was executed)
            try {
                harness.service.debugExecute(request, response().response, "alice");
                Assert.fail("a used session must be refused");
            } catch (CommonException refused) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, refused.getCode());
                Assert.assertTrue(refused.getMessage(), refused.getMessage().contains("api.debug.session.used"));
            }
            // someone else's session is not found — and nothing runs
            com.cs.core.exec.debug.DebugSession mallorys = registry.open("mallory");
            ApiDebugExecuteRequest stolen = debugRequest();
            stolen.setDebugSessionId(mallorys.getId());
            try {
                harness.service.debugExecute(stolen, response().response, "alice");
                Assert.fail("another user's session must not be found");
            } catch (CommonException refused) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, refused.getCode());
                Assert.assertTrue(refused.getMessage(), refused.getMessage().contains("api.debug.session.not.found"));
            }
            Assert.assertEquals("the stolen session never ran", 0, mallorys.lastSeq());
            Assert.assertEquals(com.cs.core.exec.debug.DebugSession.State.RUNNING, mallorys.getState());

            // without a session the run is as it always was
            ApiDebugExecuteRequest plain = debugRequest();
            plain.setEngine(ExecuteEngineEnum.SCRIPT);
            plain.setContextList(Collections.singletonList("return 'plain'"));
            RecordingResponse plainResponse = response();
            harness.service.debugExecute(plain, plainResponse.response, "alice");
            Assert.assertTrue(plainResponse.body(), plainResponse.body().contains("\"answer\":\"plain\""));
            Assert.assertEquals(registry.size(), 2);
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
            registry.clear();
        }
    }

    /** B2: a failing run into a session ends it FAILED with the error event at its line. */
    @Test
    public void debugExecuteEndsTheSessionFailedWithTheErrorEvent() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4262L, "h2-session-fail", "1", "jdbc:h2:mem:assignmentDebugSessionFail;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;
        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(), org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        com.cs.core.exec.debug.DebugSessionRegistry registry = com.cs.core.exec.debug.DebugSessionRegistry.getInstance();
        registry.clear();
        try (Registration ignored = environmentOnly()) {
            com.cs.core.exec.debug.DebugSession session = registry.open("alice");
            ApiDebugExecuteRequest request = debugRequest();
            request.setEngine(ExecuteEngineEnum.SCRIPT);
            request.setDebugSessionId(session.getId());
            request.setContextList(Collections.singletonList("def n = 1\nthrow new IllegalStateException('boom')"));
            RecordingResponse response = response();
            harness.service.debugExecute(request, response.response, "alice");
            Assert.assertTrue(response.body(), response.body().contains("boom"));
            Assert.assertEquals(com.cs.core.exec.debug.DebugSession.State.FAILED, session.getState());
            com.cs.core.exec.debug.DebugEvent error = session.snapshot().get(session.size() - 2);
            Assert.assertEquals(com.cs.core.exec.debug.DebugEvent.ERROR, error.getKind());
            Assert.assertEquals(2, error.getLine());
            Assert.assertEquals(com.cs.core.exec.debug.DebugEvent.DONE, session.snapshot().get(session.size() - 1).getKind());
            // the debug listener is gone from the request thread: the next run without a session feeds nothing
            Assert.assertNull(com.cs.core.exec.logger.DebugExecuteLogger.listener());
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
            registry.clear();
        }
    }

    @Test
    public void debugExecuteRunsAgainstH2AndWritesSuccessJson() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4242L, "h2", "1", "jdbc:h2:mem:assignmentDebug;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(),
                org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            ApiDebugExecuteRequest request = debugRequest();
            request.setContextList(Arrays.asList("select 1", "select 2"));

            RecordingResponse response = response();
            harness.service.debugExecute(request, response.response);

            Assert.assertEquals(200, response.status());
            Assert.assertTrue("application/json", String.valueOf(response.contentType()).startsWith("application/json"));
            String json = response.body();
            Assert.assertTrue("success payload must carry the answer", json.contains("answer"));
            Assert.assertTrue(json.contains("logs"));
            Assert.assertTrue(json.contains("types"));
            Assert.assertEquals(1, harness.debugHooks.size());
            ApiDebugPostContext context = harness.debugHooks.get(0);
            Assert.assertTrue(context.isSuccess());
            Assert.assertNotNull(context.getAnswer());
            Assert.assertNull(context.getErrorMessage());
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }

    /**
     * F4: the debug run applies the post script as the gateway does — a non-null return replaces the engine's answer
     * and its resp decisions reach the summary, a last statement without a value keeps the answer, and a failure is
     * placed at the post script's line and named as the post script's, so the drawer marks the right editor.
     */
    @Test
    public void debugExecuteRunsThePostScriptOverTheSqlAnswer() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4263L, "h2-post-script", "1", "jdbc:h2:mem:assignmentDebugPostScript;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(),
                org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            ApiDebugExecuteRequest masked = debugRequest();
            masked.setPostScript("resp.header('X-Masked', '1')\nreturn [masked: true]");
            RecordingResponse maskedResponse = response();
            harness.service.debugExecute(masked, maskedResponse.response);
            Assert.assertEquals(200, maskedResponse.status());
            Assert.assertTrue("the post script's header is in the response summary",
                    maskedResponse.body().contains("X-Masked"));
            Assert.assertEquals("the hook sees the post script's answer", Collections.singletonMap("masked", true),
                    harness.debugHooks.get(0).getAnswer());

            ApiDebugExecuteRequest plain = debugRequest();
            RecordingResponse plainResponse = response();
            harness.service.debugExecute(plain, plainResponse.response);
            Object engineAnswer = harness.debugHooks.get(1).getAnswer();

            ApiDebugExecuteRequest kept = debugRequest();
            // a statement without a value: Groovy answers a declaration with its initializer (def ignored = 1 would
            // replace the answer with 1), a loop with nothing
            kept.setPostScript("for (row in result) { }");
            RecordingResponse keptResponse = response();
            harness.service.debugExecute(kept, keptResponse.response);
            Assert.assertEquals(200, keptResponse.status());
            Assert.assertEquals("a last statement without a value keeps the engine's answer as it is",
                    engineAnswer, harness.debugHooks.get(2).getAnswer());

            ApiDebugExecuteRequest broken = debugRequest();
            broken.setPostScript("def a = null\nreturn a.length()");
            RecordingResponse failedResponse = response();
            harness.service.debugExecute(broken, failedResponse.response);
            String failed = failedResponse.body().replaceAll("\\s", "");
            Assert.assertTrue(failed, failed.contains("\"errorLine\":2"));
            Assert.assertTrue("the drawer marks the post script's editor", failed.contains("\"errorSource\":\"post\""));
            Assert.assertFalse("a failed post script is a failed run", harness.debugHooks.get(3).isSuccess());
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }
    // ------------------------------------------------------------------ remaining branch corners

    @Test
    public void parseSqlParamsNestsDottedParamsUnderASynthesizedParent() {
        // the template layer always emits the root name too, so #{lonely.child} nests under
        // a synthesized "lonely" parent even when only the dotted form appears in the SQL
        List<SqlParamParseResponse> parsed = new ApiAssignmentService()
                .parseSqlParams("SELECT 1 FROM t WHERE c = #{lonely.child}");
        Assert.assertEquals(1, parsed.size());
        Assert.assertEquals("lonely", parsed.get(0).getName());
        Assert.assertEquals(1, parsed.get(0).getChildren().size());
        Assert.assertEquals("child", parsed.get(0).getChildren().get(0).getName());
    }

    @Test
    public void createAssignmentRejectsNullMethodWithAValidPath() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest().withPath("demo").withMethod(null);
        try {
            harness.service.createAssignment(request);
            Assert.fail("null method must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentRejectsNullMethodWithAValidPath() {
        Harness harness = new Harness();
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withMethod(null);
        try {
            harness.service.updateAssignment(request);
            Assert.fail("null method must be rejected on update");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentRejectsNullDatasourceId() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.GET, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withDatasourceId(null);
        try {
            harness.service.updateAssignment(request);
            Assert.fail("null datasource id must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void updateAssignmentAcceptsPostBodyParamsAndKeepsExplicitNaming() {
        Harness harness = new Harness();
        harness.assignment.byId = ApiAssignments.stored(1L, HttpMethodEnum.POST, "/demo");
        ApiAssignments.SaveRequest request = ApiAssignments.updateRequest().withMethod(HttpMethodEnum.POST);
        // POST keeps REQUEST_BODY parameters legal: the no-body guard is skipped
        com.cs.common.dto.ItemParam bodyParam = new com.cs.common.dto.ItemParam();
        bodyParam.setName("payload");
        bodyParam.setType(ParamTypeEnum.STRING);
        bodyParam.setLocation(ParamLocationEnum.REQUEST_BODY);
        request.setParams(new ArrayList<>(Collections.singletonList(bodyParam)));
        request.setNamingStrategy(NamingStrategyEnum.SNAKE_CASE); // explicit: defaulting skipped

        harness.service.updateAssignment(request);

        ApiAssignmentEntity saved = harness.assignment.updated.get(0);
        Assert.assertEquals(NamingStrategyEnum.SNAKE_CASE, saved.getNamingStrategy());
        Assert.assertEquals(1, saved.getParams().size());
        Assert.assertEquals(ParamLocationEnum.REQUEST_BODY, saved.getParams().get(0).getLocation());
    }

    @Test
    public void publishWithAnEmptyContextListStillCutsTheVersion() {
        Harness harness = new Harness();
        ApiAssignmentEntity entity = assignmentEntityWithFullState();
        entity.setContextList(new ArrayList<ApiContextEntity>()); // SQL engine, nothing to scan
        harness.assignment.byId = entity;
        harness.versionCommit.byCommitId = VersionCommitEntity.builder().id(900L).bizId(1L).build();

        AssignmentPublishRequest publishRequest = new AssignmentPublishRequest();
        publishRequest.setId(1L);
        harness.service.publish(publishRequest);

        // an empty context list carries no ${} at all (whether the warning was even attempted is a
        // log line, not observable here); what is observable: the version is still cut
        Assert.assertEquals(1, harness.versionCommit.created.size());
    }

    @Test
    public void listAllHandlesEmptyPagesAndOfflineRows() {
        Harness harness = new Harness();
        AssignmentSearchRequest request = new AssignmentSearchRequest();
        request.setPage(1);
        request.setSize(10);
        try {
            harness.assignment.searchResult = Collections.emptyList();
            PageResult<ApiAssignmentBaseResponse> empty = harness.service.listAll(request);
            Assert.assertTrue("an empty search must produce an empty page", empty.getData().isEmpty());
        } finally {
            PageHelper.clearPage();
        }

        try {
            harness.assignment.searchResult = Collections.singletonList(assignmentEntityWithFullState());
            // filterOnlineList stays empty: the row is a draft, not online
            PageResult<ApiAssignmentBaseResponse> page = harness.service.listAll(request);
            Assert.assertEquals(1, page.getData().size());
            Assert.assertFalse("no online row means status false", page.getData().get(0).getStatus());
            Assert.assertNull(page.getData().get(0).getVersion());
        } finally {
            PageHelper.clearPage();
        }
    }

    @Test
    public void searchHandlesEmptyPagesAndOfflineRows() {
        Harness harness = new Harness();
        ApiOnlineSearchRequest request = new ApiOnlineSearchRequest();
        request.setPage(1);
        request.setSize(10);
        try {
            harness.online.searchResult = Collections.emptyList();
            Assert.assertTrue(harness.service.search(request).getData().isEmpty());
        } finally {
            PageHelper.clearPage();
        }

        try {
            harness.online.searchResult = Collections.singletonList(assignmentEntityWithFullState());
            PageResult<ApiAssignmentBaseResponse> page = harness.service.search(request);
            Assert.assertEquals(1, page.getData().size());
            Assert.assertFalse("offline rows carry no version", page.getData().get(0).getStatus());
        } finally {
            PageHelper.clearPage();
        }
    }

    @Test
    public void debugExecuteMapsTheFullParameterMatrixAgainstH2() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4243L, "h2-full", "1", "jdbc:h2:mem:assignmentDebugFull;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(),
                org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            ApiDebugExecuteRequest request = debugRequest();
            // one script that echoes what the mapping produced, so the mapped values are visible in the
            // answer ("select 1" only showed that nothing blew up); an explicit strategy skips defaulting
            request.setContextList(Collections.singletonList(
                    "select #{ids[0]} as id_a, #{ids[1]} as id_b, #{user.level} as lvl, "
                            + "#{user.tags[0]} as tag_a, #{user.note} as note_val"));
            request.setNamingStrategy(NamingStrategyEnum.SNAKE_CASE);
            List<ParamValue> params = new ArrayList<>();

            // required top-level array with values passes validation and binds element-wise
            ParamValue requiredArray = new ParamValue();
            requiredArray.setName("ids");
            requiredArray.setType(ParamTypeEnum.LONG);
            requiredArray.setRequired(true);
            requiredArray.setIsArray(true);
            requiredArray.setArrayValues(Arrays.asList("1", "2"));
            params.add(requiredArray);

            // required OBJECT whose children include a filled required array child
            ParamValue object = new ParamValue();
            object.setName("user");
            object.setType(ParamTypeEnum.OBJECT);
            object.setRequired(true);
            ParamValue.BaseParamValue arrayChild = new ParamValue.BaseParamValue();
            arrayChild.setName("tags");
            arrayChild.setType(ParamTypeEnum.STRING);
            arrayChild.setRequired(true);
            arrayChild.setIsArray(true);
            arrayChild.setArrayValues(Collections.singletonList("t"));
            ParamValue.BaseParamValue scalarChild = new ParamValue.BaseParamValue();
            scalarChild.setName("level");
            scalarChild.setType(ParamTypeEnum.LONG);
            scalarChild.setRequired(true);
            scalarChild.setValue("9");
            ParamValue.BaseParamValue optionalChild = new ParamValue.BaseParamValue();
            optionalChild.setName("note");
            optionalChild.setType(ParamTypeEnum.STRING);
            optionalChild.setRequired(false);
            optionalChild.setValue("hi"); // non-blank optional value is used as-is
            object.setChildren(new ArrayList<>(Arrays.asList(arrayChild, scalarChild, optionalChild)));
            params.add(object);

            // object-array WITH children: the non-blank optional child value is taken directly
            ParamValue objectArray = new ParamValue();
            objectArray.setName("objs");
            objectArray.setType(ParamTypeEnum.OBJECT);
            objectArray.setIsArray(true);
            objectArray.setChildren(new ArrayList<>(Collections.singletonList(optionalChild)));
            params.add(objectArray);

            // object-array WITHOUT children maps to nothing (no put, no throw)
            ParamValue bareArrayObject = new ParamValue();
            bareArrayObject.setName("bareObjs");
            bareArrayObject.setType(ParamTypeEnum.OBJECT);
            bareArrayObject.setIsArray(true);
            params.add(bareArrayObject);

            // ... and one with an explicitly EMPTY children list: the child loop never runs
            ParamValue emptyChildrenArrayObject = new ParamValue();
            emptyChildrenArrayObject.setName("emptyKidsObjs");
            emptyChildrenArrayObject.setType(ParamTypeEnum.OBJECT);
            emptyChildrenArrayObject.setIsArray(true);
            emptyChildrenArrayObject.setChildren(new ArrayList<ParamValue.BaseParamValue>());
            params.add(emptyChildrenArrayObject);

            request.setParamValues(params);

            RecordingResponse response = response();
            harness.service.debugExecute(request, response.response);

            Assert.assertEquals(1, harness.debugHooks.size());
            Assert.assertTrue("the full matrix must run green: " + response.body(), harness.debugHooks.get(0).isSuccess());
            // the mapping is what this test is about: every mapped value is read back from the row
            List<?> rows = (List<?>) harness.debugHooks.get(0).getAnswer();
            Assert.assertEquals(1, rows.size());
            Map<?, ?> row = (Map<?, ?>) rows.get(0);
            Assert.assertEquals("required array element, converted to LONG", Long.valueOf(1L), columnValue(row, "id_a"));
            Assert.assertEquals("second element of the same array", Long.valueOf(2L), columnValue(row, "id_b"));
            Assert.assertEquals("required scalar child of the OBJECT, converted", Long.valueOf(9L), columnValue(row, "lvl"));
            Assert.assertEquals("required array child of the OBJECT", "t", columnValue(row, "tag_a"));
            Assert.assertEquals("optional child value used as given", "hi", columnValue(row, "note_val"));
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }

    @Test
    public void debugExecuteWithoutScriptsYieldsANullAnswer() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSources.h2(4245L, "h2-empty", "1", "jdbc:h2:mem:assignmentDebugEmpty;MODE=MySQL;DB_CLOSE_DELAY=-1");
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl(entity.getUrl());
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(),
                org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            ApiDebugExecuteRequest request = debugRequest();
            request.setContextList(Collections.emptyList()); // zero scripts: zero results

            harness.service.debugExecute(request, response().response);

            Assert.assertTrue(harness.debugHooks.get(0).isSuccess());
            Assert.assertNull("no script means no answer payload",
                    harness.debugHooks.get(0).getAnswer());
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }

    @Test
    public void debugExecuteOnHttpDatasourceWithAScriptEngineKeepsScalarAnswers() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSourceEntity.builder()
                .id(4246L).name("http-script").type(ProductTypeEnum.HTTP)
                .version("1").driver("ignored")
                .url("jdbc:restful://http://fakehost:8080")
                .username("user").password("").build();
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl("jdbc:h2:mem:assignmentDebugHttpScript;MODE=MySQL;DB_CLOSE_DELAY=-1");
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(),
                org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            ApiDebugExecuteRequest request = debugRequest();
            request.setEngine(ExecuteEngineEnum.SCRIPT);
            request.setContextList(Collections.singletonList("1+1")); // evaluates to a scalar

            harness.service.debugExecute(request, response().response);

            // an HTTP datasource with a non-list answer: the unwrap branch must not fire
            Assert.assertTrue(harness.debugHooks.get(0).isSuccess());
            Assert.assertEquals(2, harness.debugHooks.get(0).getAnswer());
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }

    @Test
    public void debugExecuteOnHttpDatasourcesUnwrapsListAnswers() throws Exception {
        Harness harness = new Harness();
        DataSourceEntity entity = DataSourceEntity.builder()
                .id(4244L).name("http").type(ProductTypeEnum.HTTP)
                .version("1").driver("ignored")
                .url("jdbc:restful://http://fakehost:8080")
                .username("user").password("").build();
        harness.dataSource.byId = entity;

        HikariDataSource h2 = new HikariDataSource();
        h2.setJdbcUrl("jdbc:h2:mem:assignmentDebugHttp;MODE=MySQL;DB_CLOSE_DELAY=-1");
        h2.setUsername("sa");
        h2.setPassword("");
        Map<Long, Object> datasourceMap = staticMap(DataSourceUtilsHolder.datasourceMapField());
        datasourceMap.put(entity.getId(),
                org.apache.commons.lang3.tuple.Pair.of((Object) entity, (Object) h2));
        try (Registration ignored = environmentOnly()) {
            // two scripts on an HTTP datasource: the list of both results is unwrapped to its first entry,
            // which is the row list of the first script
            ApiDebugExecuteRequest twoScripts = debugRequest();
            twoScripts.setContextList(Arrays.asList("select 1", "select 2"));
            RecordingResponse two = response();
            harness.service.debugExecute(twoScripts, two.response);
            Assert.assertTrue("multi-script HTTP debug must succeed: " + two.body(),
                    harness.debugHooks.get(0).isSuccess());
            Assert.assertEquals("the list of the two script results is unwrapped to the first script's rows",
                    Collections.singletonList(Collections.singletonMap("1", 1)),
                    harness.debugHooks.get(0).getAnswer());

            // one script: its single result is a row list too, so the unwrap hands out the first row, not a list
            ApiDebugExecuteRequest oneScript = debugRequest();
            oneScript.setContextList(Collections.singletonList("select 1"));
            harness.service.debugExecute(oneScript, response().response);
            Assert.assertTrue(harness.debugHooks.get(1).isSuccess());
            Assert.assertEquals("a single script's row list is unwrapped to its first row",
                    Collections.singletonMap("1", 1), harness.debugHooks.get(1).getAnswer());
        } finally {
            datasourceMap.remove(entity.getId());
            h2.close();
        }
    }

    private static final class DataSourceUtilsHolder {
        private static Field DATASOURCE_MAP_FIELD;

        static Field datasourceMapField() throws Exception {
            if (null == DATASOURCE_MAP_FIELD) {
                DATASOURCE_MAP_FIELD = com.cs.core.util.DataSourceUtils.class.getDeclaredField("datasourceMap");
                DATASOURCE_MAP_FIELD.setAccessible(true);
            }
            return DATASOURCE_MAP_FIELD;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Object> staticMap(Field field) throws Exception {
        return (Map<Long, Object>) field.get(null);
    }

    /**
     * Installs a container that can only serve an {@link org.springframework.core.env.Environment}
     * whose properties are all unset - enough for DataSourceUtils.decrypt() to skip AES work while
     * nothing else in the debug path consults the container. Closing the registration restores
     * what was registered before.
     */
    private static Registration environmentOnly() {
        return HutoolSpringStub.install(HutoolSpringStub.environment(Collections.emptyMap()));
    }

    /** Value of the column whose name matches ignoring case and underscores (the naming strategy rewrites labels). */
    private static Object columnValue(Map<?, ?> row, String column) {
        String wanted = column.replace("_", "");
        for (Map.Entry<?, ?> entry : row.entrySet()) {
            if (wanted.equalsIgnoreCase(String.valueOf(entry.getKey()).replace("_", ""))) {
                return entry.getValue();
            }
        }
        throw new AssertionError("no column " + column + " in " + row);
    }

    private static ApiDebugExecuteRequest debugRequest() {
        ApiDebugExecuteRequest request = new ApiDebugExecuteRequest();
        request.setDataSourceId(2L);
        request.setEngine(ExecuteEngineEnum.SQL);
        request.setContextList(Collections.singletonList("select 1"));
        request.setFormatMap(new ArrayList<>());
        return request;
    }

    private static RecordingResponse response() {
        return new RecordingResponse();
    }

    /** A mock response the debug path answers into; the accessors read back what was set on it. */
    private static final class RecordingResponse {
        final MockHttpServletResponse response = ServletTestSupport.response();

        int status() {
            return response.getStatus();
        }

        String contentType() {
            return response.getContentType();
        }

        String body() {
            return ServletTestSupport.body(response);
        }
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // harness
    /////////////////////////////////////////////////////////////////////////////////////

    private static ApiAssignmentSaveRequest validCreateRequest() {
        return ApiAssignments.saveRequest();
    }

    private static ApiAssignmentSaveRequest validGraphqlRequest() {
        ApiAssignments.SaveRequest request = ApiAssignments.saveRequest()
                .withEngine(ExecuteEngineEnum.GRAPHQL)
                .withMethod(HttpMethodEnum.POST)
                .withContextList(Collections.singletonList(VALID_SDL));
        return request;
    }

    private static ApiAssignmentEntity assignmentEntityWithFullState() {
        ApiAssignmentEntity entity = ApiAssignmentEntity.builder()
                .id(1L)
                .groupId(10L)
                .moduleId(20L)
                .datasourceId(2L)
                .name("demo")
                .method(HttpMethodEnum.POST)
                .path("demo")
                .open(true)
                .alarm(false)
                .engine(ExecuteEngineEnum.SQL)
                .build();
        Map<DataTypeFormatEnum, String> responseFormat = new EnumMap<>(DataTypeFormatEnum.class);
        responseFormat.put(DataTypeFormatEnum.DATE, "yyyy-MM-dd");
        entity.setResponseFormat(responseFormat);
        ApiContextEntity context = new ApiContextEntity("select 1");
        entity.setContextList(new ArrayList<>(Collections.singletonList(context)));
        return entity;
    }

    private static final class FakeAssignmentDao extends ApiAssignmentDao {
        ApiAssignmentEntity byId;
        ApiAssignmentEntity byUk;
        /** The path the last uniqueness lookup was asked for. */
        String lastUkPath;
        List<ApiAssignmentEntity> searchResult = Collections.emptyList();
        /** What getByIds answers, whatever the ids. */
        List<ApiAssignmentEntity> byIds = Collections.emptyList();
        final List<ApiAssignmentEntity> inserted = new ArrayList<>();
        final List<ApiAssignmentEntity> updated = new ArrayList<>();
        final List<Long> deleted = new ArrayList<>();
        final List<Long> resetGroups = new ArrayList<>();
        final List<Object[]> groupUpdates = new ArrayList<>();
        private long nextId = 777L;
        /** The row as the last update left it; the first update starts from {@link #byId}. */
        ApiAssignmentEntity stored;

        @Override
        public ApiAssignmentEntity getById(Long id, boolean withSql) {
            return byId;
        }

        @Override
        public ApiAssignmentEntity getByUk(HttpMethodEnum method, String path) {
            lastUkPath = path;
            return byUk;
        }

        @Override
        public void insert(ApiAssignmentEntity entity) {
            if (null == entity.getId()) {
                entity.setId(nextId++);
            }
            inserted.add(entity);
        }

        @Override
        public void update(ApiAssignmentEntity entity) {
            updated.add(entity);
            stored = storedAfterUpdate(null == stored ? byId : stored, entity);
        }

        @Override
        public void deleteById(Long id) {
            deleted.add(id);
        }

        @Override
        public void resetGroupByGroupId(Long groupId) {
            resetGroups.add(groupId);
        }

        @Override
        public void updateGroup(Long groupId, List<Long> ids) {
            groupUpdates.add(new Object[]{groupId, ids});
        }

        @Override
        public List<ApiAssignmentEntity> searchAll(Long groupId, Long moduleId, Boolean open, Boolean dollarAllowed,
                                                   String searchText, Boolean online) {
            return searchResult;
        }

        @Override
        public List<ApiAssignmentEntity> getByIds(List<Long> ids) {
            List<ApiAssignmentEntity> found = new ArrayList<>();
            for (ApiAssignmentEntity entity : byIds) {
                if (ids.contains(entity.getId())) {
                    found.add(entity);
                }
            }
            return found;
        }
    }

    /** The context table as the content search sees it: what the mapper answered, and what it was asked. */
    private static final class FakeContextDao extends com.cs.persistence.dao.ApiContextDao {
        List<ApiContextEntity> hits = Collections.emptyList();
        String lastPattern;
        String lastEngine;

        @Override
        public List<ApiContextEntity> searchByContent(String pattern, String engine) {
            lastPattern = pattern;
            lastEngine = engine;
            return hits;
        }
    }

    private static final class FakeOnlineDao extends ApiOnlineDao {
        ApiAssignmentEntity byApiId;
        ApiIdVersion filterOnlineSingle;
        List<ApiIdVersion> filterOnlineList = Collections.emptyList();
        List<ApiAssignmentEntity> searchResult = Collections.emptyList();
        Long commitIdByUk;
        final List<ApiOnlineEntity> upserted = new ArrayList<>();
        final List<Long> deletedByApiId = new ArrayList<>();
        final List<Long> resetGroups = new ArrayList<>();
        final List<Object[]> groupUpdates = new ArrayList<>();
        final List<Object[]> onlineSearchCalls = new ArrayList<>();

        @Override
        public ApiAssignmentEntity getByApiId(Long apiId) {
            return byApiId;
        }

        @Override
        public ApiIdVersion filterOnline(Long apiId) {
            return filterOnlineSingle;
        }

        @Override
        public List<ApiIdVersion> filterOnline(List<Long> apiIds) {
            return filterOnlineList;
        }

        @Override
        public Long getCommitIdByUk(HttpMethodEnum method, String path) {
            return commitIdByUk;
        }

        @Override
        public void upsert(ApiOnlineEntity entity) {
            upserted.add(entity);
        }

        @Override
        public void deleteByApiId(Long apiId) {
            deletedByApiId.add(apiId);
        }

        @Override
        public void resetGroupByGroupId(Long groupId) {
            resetGroups.add(groupId);
        }

        @Override
        public void updateGroup(Long groupId, List<Long> ids) {
            groupUpdates.add(new Object[]{groupId, ids});
        }

        @Override
        public List<ApiAssignmentEntity> searchAll(List<Long> groupIds, List<Long> moduleIds, Boolean open,
                                                   String searchText) {
            onlineSearchCalls.add(new Object[]{groupIds, moduleIds, open, searchText});
            return searchResult;
        }
    }

    private static final class FakeVersionCommitDao extends VersionCommitDao {
        VersionCommitEntity byCommitId;
        VersionCommitEntity latest;
        List<VersionCommitEntity> versions = Collections.emptyList();
        final List<Object[]> created = new ArrayList<>();
        int byCommitIdCalls;

        @Override
        public VersionCommitEntity createVersion(Long bizId, String description, String content) {
            created.add(new Object[]{bizId, description, content});
            return VersionCommitEntity.builder().id(900L).bizId(bizId).version(1)
                    .description(description).content(content).build();
        }

        @Override
        public VersionCommitEntity getByCommitId(Long commitId) {
            byCommitIdCalls++;
            return byCommitId;
        }

        @Override
        public VersionCommitEntity getLatestVersion(Long bizId) {
            return latest;
        }

        @Override
        public List<VersionCommitEntity> getVersionList(Long bizId, boolean withContent) {
            return versions;
        }
    }

    private static final class FakeDataSourceDao extends DataSourceDao {
        DataSourceEntity byId = DataSourceEntity.builder()
                .id(2L).name("ds").type(ProductTypeEnum.MYSQL).build();
        List<DataSourceEntity> all = Collections.emptyList();

        @Override
        public DataSourceEntity getById(Long id) {
            return byId;
        }

        @Override
        public List<DataSourceEntity> listAll() {
            return all;
        }
    }

    private static final class FakeGroupDao extends ApiGroupDao {
        ApiGroupEntity byId = ApiGroupEntity.builder().id(10L).name("g").build();
        List<ApiGroupEntity> all = Collections.emptyList();

        @Override
        public ApiGroupEntity getById(Long id) {
            return byId;
        }

        @Override
        public List<ApiGroupEntity> listAll() {
            return all;
        }
    }

    private static final class FakeModuleDao extends ApiModuleDao {
        List<ApiModuleEntity> all = Collections.emptyList();

        @Override
        public List<ApiModuleEntity> listAll() {
            return all;
        }
    }

    private static final class FakeDriverLoadService extends DriverLoadService {
        @Override
        public File getVersionDriverFile(ProductTypeEnum dbTypeEnum, String driverVersion) {
            return new File(".");
        }
    }

    private static final class Harness {
        final FakeAssignmentDao assignment = new FakeAssignmentDao();
        final FakeContextDao context = new FakeContextDao();
        final FakeOnlineDao online = new FakeOnlineDao();
        final FakeVersionCommitDao versionCommit = new FakeVersionCommitDao();
        final FakeDataSourceDao dataSource = new FakeDataSourceDao();
        final FakeGroupDao group = new FakeGroupDao();
        final FakeModuleDao module = new FakeModuleDao();
        final List<ApiDebugPostContext> debugHooks = new ArrayList<>();
        ApiAssignmentService service;

        Harness() {
            service = new ApiAssignmentService();
            DataTaskTestSupport.setField(service, "apiAssignmentDao", assignment);
            DataTaskTestSupport.setField(service, "apiContextDao", context);
            DataTaskTestSupport.setField(service, "apiOnlineDao", online);
            DataTaskTestSupport.setField(service, "versionCommitDao", versionCommit);
            DataTaskTestSupport.setField(service, "dataSourceDao", dataSource);
            DataTaskTestSupport.setField(service, "apiGroupDao", group);
            DataTaskTestSupport.setField(service, "apiModuleDao", module);
            DataTaskTestSupport.setField(service, "driverLoadService", new FakeDriverLoadService());
            DataTaskTestSupport.setField(service, "postProcessors", new ApiAssignmentPostProcessors(
                    Collections.singletonList(new ApiAssignmentPostProcessor() {
                        @Override
                        public void postDebug(ApiDebugPostContext context) {
                            debugHooks.add(context);
                        }
                    }), null));
        }
    }

    private static String renderAssignmentSearch(org.apache.ibatis.scripting.xmltags.XMLLanguageDriver driver,
                                                 org.apache.ibatis.session.Configuration configuration,
                                                 String script, Boolean online) {
        return renderAssignmentSearch(driver, configuration, script, online, null);
    }

    private static String renderAssignmentSearch(org.apache.ibatis.scripting.xmltags.XMLLanguageDriver driver,
                                                 org.apache.ibatis.session.Configuration configuration,
                                                 String script, Boolean online, Boolean dollarAllowed) {
        Map<String, Object> params = new HashMap<>();
        params.put("groupId", null);
        params.put("moduleId", null);
        params.put("open", null);
        params.put("dollarAllowed", dollarAllowed);
        params.put("searchText", null);
        params.put("online", online);
        org.apache.ibatis.mapping.SqlSource sqlSource = driver.createSqlSource(configuration, script, Map.class);
        return sqlSource.getBoundSql(params).getSql().toLowerCase().replaceAll("\\s+", " ");
    }

    private static ApiAssignmentSaveRequest validUpdateRequest() {
        return ApiAssignments.updateRequest();
    }

    private static final String GRAPHQL_SDL = "type Query { users: [User] @sql(sql: \"select 1\") }\n"
            + "type User { id: Long }";

    /**
     * The exact pair the manager UI submits for a GraphQL interface: query is the document,
     * variables is an opaque JSON object (OBJECT without children) bound by the engine itself.
     */
    private static List<ItemParam> graphqlSubmittedParams() {
        ItemParam query = ItemParams.of(Constants.PARAM_GRAPHQL_QUERY, ParamTypeEnum.STRING,
                ParamLocationEnum.REQUEST_BODY, false, true);
        ItemParam variables = ItemParams.object(Constants.PARAM_GRAPHQL_VARIABLES, ParamLocationEnum.REQUEST_BODY);
        return new ArrayList<>(Arrays.asList(query, variables));
    }

    private static ApiAssignmentSaveRequest validGraphqlCreateRequest() {
        ApiAssignmentSaveRequest request = new ApiAssignmentSaveRequest();
        request.setGroupId(10L);
        request.setModuleId(20L);
        request.setDatasourceId(2L);
        request.setName("gql-demo");
        request.setMethod(HttpMethodEnum.POST);
        request.setContentType("application/json");
        request.setPath("gql/demo");
        request.setOpen(false);
        request.setAlarm(false);
        request.setEngine(ExecuteEngineEnum.GRAPHQL);
        request.setContextList(Collections.singletonList(GRAPHQL_SDL));
        request.setParams(graphqlSubmittedParams());
        request.setFormatMap(new ArrayList<DataTypeFormatMapValue>());
        return request;
    }

    private static ApiAssignmentSaveRequest validGraphqlUpdateRequest() {
        ApiAssignmentSaveRequest request = validGraphqlCreateRequest();
        request.setId(1L);
        request.setPath("/demo");
        return request;
    }

    private static CreateHarness wireCreateService() {
        CreateHarness harness = new CreateHarness();
        ApiAssignmentService service = new ApiAssignmentService();
        DataTaskTestSupport.setField(service, "apiAssignmentDao", new ApiAssignmentDao() {
            @Override
            public ApiAssignmentEntity getByUk(HttpMethodEnum method, String path) {
                return null;
            }

            @Override
            public void insert(ApiAssignmentEntity entity) {
                harness.inserted.add(entity);
            }
        });
        DataTaskTestSupport.setField(service, "dataSourceDao", new DataSourceDao() {
            @Override
            public DataSourceEntity getById(Long id) {
                return new DataSourceEntity();
            }
        });
        harness.service = service;
        return harness;
    }

    private static UpdateHarness wireUpdateService(ApiAssignmentEntity exists) {
        UpdateHarness harness = new UpdateHarness();
        ApiAssignmentService service = new ApiAssignmentService();
        DataTaskTestSupport.setField(service, "apiAssignmentDao", new ApiAssignmentDao() {
            @Override
            public ApiAssignmentEntity getById(Long id, boolean withSql) {
                return exists;
            }

            @Override
            public void update(ApiAssignmentEntity entity) {
                harness.updated.add(entity);
                harness.stored = storedAfterUpdate(null == harness.stored ? exists : harness.stored, entity);
            }
        });
        DataTaskTestSupport.setField(service, "dataSourceDao", new DataSourceDao() {
            @Override
            public DataSourceEntity getById(Long id) {
                return new DataSourceEntity();
            }
        });
        DataTaskTestSupport.setField(service, "postProcessors", new ApiAssignmentPostProcessors(
                Collections.singletonList(new ApiAssignmentPostProcessor() {
                    @Override
                    public void postUpdate(ApiUpdatePostContext context) {
                        harness.fired.add(context);
                    }
                }), new ApplicationEventPublisher() {
            @Override
            public void publishEvent(ApplicationEvent event) {
                harness.events.add(event);
            }

            @Override
            public void publishEvent(Object event) {
                harness.events.add(event);
            }
        }));
        harness.service = service;
        return harness;
    }

    private static ListHarness wireListService() {
        ListHarness harness = new ListHarness();
        ApiAssignmentService service = new ApiAssignmentService();
        DataTaskTestSupport.setField(service, "apiModuleDao", new ApiModuleDao() {
            @Override
            public List<ApiModuleEntity> listAll() {
                return new ArrayList<>();
            }
        });
        DataTaskTestSupport.setField(service, "apiGroupDao", new ApiGroupDao() {
            @Override
            public List<ApiGroupEntity> listAll() {
                return new ArrayList<>();
            }
        });
        DataTaskTestSupport.setField(service, "apiAssignmentDao", new ApiAssignmentDao() {
            @Override
            public List<ApiAssignmentEntity> searchAll(Long groupId, Long moduleId, Boolean open, Boolean dollarAllowed,
                                                       String searchText, Boolean online) {
                harness.searched.add(new SearchCall(groupId, moduleId, open, dollarAllowed, searchText, online));
                return Collections.singletonList(ApiAssignmentEntity.builder()
                        .id(1L).name("demo").method(HttpMethodEnum.GET).path("/demo").build());
            }
        });
        DataTaskTestSupport.setField(service, "apiOnlineDao", new ApiOnlineDao() {
            @Override
            public List<ApiIdVersion> filterOnline(List<Long> apiIds) {
                if (apiIds.contains(1L)) {
                    return Collections.singletonList(
                            ApiIdVersion.builder().apiId(1L).commitId(100L).version(3).build());
                }
                return Collections.emptyList();
            }

            @Override
            public List<ApiAssignmentEntity> searchAll(List<Long> groupIds, List<Long> moduleIds, Boolean open,
                                                       String searchText) {
                harness.onlineTableQueries++;
                return Collections.emptyList();
            }
        });
        harness.service = service;
        return harness;
    }

    private static final class SearchCall {
        final Long groupId;
        final Long moduleId;
        final Boolean open;
        final Boolean dollarAllowed;
        final String searchText;
        final Boolean online;

        SearchCall(Long groupId, Long moduleId, Boolean open, Boolean dollarAllowed,
                   String searchText, Boolean online) {
            this.groupId = groupId;
            this.moduleId = moduleId;
            this.open = open;
            this.dollarAllowed = dollarAllowed;
            this.searchText = searchText;
            this.online = online;
        }
    }

    private static final class ListHarness {
        final List<SearchCall> searched = new ArrayList<>();
        int onlineTableQueries;
        ApiAssignmentService service;
    }

    /**
     * The row an {@code updateById} leaves behind under the default NOT_NULL strategy, which a fake that
     * only records the handed-in entity does not show: a null field keeps the stored value — unless the
     * column is annotated ALWAYS (written as submitted, null included) or NEVER (never written). The rules
     * are read off the entity's own {@code @TableField} annotations, so the fake follows the real columns.
     */
    private static ApiAssignmentEntity storedAfterUpdate(ApiAssignmentEntity stored, ApiAssignmentEntity submitted) {
        ApiAssignmentEntity row = new ApiAssignmentEntity();
        if (null != stored) {
            BeanUtil.copyProperties(stored, row);
        }
        for (Field field : ApiAssignmentEntity.class.getDeclaredFields()) {
            TableField column = field.getAnnotation(TableField.class);
            if (null == column || !column.exist() || Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            FieldStrategy strategy = column.updateStrategy();
            Object value = BeanUtil.getFieldValue(submitted, field.getName());
            boolean written = FieldStrategy.ALWAYS == strategy
                    || (FieldStrategy.NEVER != strategy && null != value);
            if (written) {
                BeanUtil.setFieldValue(row, field.getName(), value);
            }
        }
        return row;
    }

    private static final class UpdateHarness {
        final List<ApiAssignmentEntity> updated = new ArrayList<>();
        final List<ApiUpdatePostContext> fired = new ArrayList<>();
        final List<Object> events = new ArrayList<>();
        /** The row as the last update left it, starting from the one {@code getById} answers. */
        ApiAssignmentEntity stored;
        ApiAssignmentService service;
    }

    private static final class CreateHarness {
        final List<ApiAssignmentEntity> inserted = new ArrayList<>();
        ApiAssignmentService service;
    }
}
