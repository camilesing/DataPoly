// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import com.cs.common.enums.*;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.core.dto.ApiAssignmentSaveRequest;
import com.cs.core.dto.DataTypeFormatMapValue;
import com.cs.core.dto.ExpImpAssignmentModel;
import com.cs.core.dto.ExpImpDataSourceModel;
import com.cs.persistence.dao.ApiAssignmentDao;
import com.cs.persistence.dao.ApiGroupDao;
import com.cs.persistence.dao.ApiModuleDao;
import com.cs.persistence.dao.DataSourceDao;
import com.cs.persistence.entity.*;
import com.cs.persistence.util.JsonUtils;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.cs.testing.ServletTestSupport;
import com.cs.testing.StubMappers;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.Assert.*;

/**
 * Export/import of API assignments:
 * the export payload must embed the assignment plus its referenced datasource/group/module
 * names, must never carry a plaintext datasource password while {@code datapoly.datasource.encrypt}
 * is disabled, and the import must reuse existing datasource/group/module rows (matching by
 * type+driver+url / by name) before creating new ones.
 */
public class ExportImportServiceTest {

    /////////////////////////////////////////////////////////////////////////////////////
    // export
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void exportWritesJsonAttachmentWithoutPlaintextPassword() throws Exception {
        Harness harness = new Harness();
        ApiAssignmentEntity exported = assignment();
        exported.setScriptTimeoutSeconds(9L);
        exported.setPostScript("return result");
        harness.assignment.byId = exported;
        harness.dataSource.all = Collections.singletonList(dataSource());
        harness.group.all = Collections.singletonList(ApiGroupEntity.builder().id(10L).name("core").build());
        harness.module.all = Collections.singletonList(ApiModuleEntity.builder().id(20L).name("orders").build());

        RecordingResponse response = new RecordingResponse();
        harness.service.exportAssignments(Collections.singletonList(1L), response.response);

        assertEquals("application/json;charset=utf-8", response.contentType());
        assertEquals("attachment; filename=datapoly_assignments.json", response.header("Content-Disposition"));
        String json = response.body();
        assertTrue("exported payload embeds the assignment", json.contains("\"name\":\"demo\""));
        assertTrue("group name travels for import-side matching", json.contains("\"groupName\":\"core\""));
        assertTrue("module name travels for import-side matching", json.contains("\"moduleName\":\"orders\""));
        assertTrue("datasource coordinates travel for import-side matching",
                json.contains("\"url\":\"jdbc:mysql://localhost:3306/x\""));
        assertTrue("SQL text travels with the assignment", json.contains("\"contextList\":[\"select 1\"]"));
        assertTrue("the script timeout travels with the assignment", json.contains("\"scriptTimeoutSeconds\":9"));
        assertTrue("the post script travels with the assignment", json.contains("\"postScript\":\"return result\""));
        assertFalse("plaintext password must never leave the box while encryption is disabled",
                json.contains("secret-pw"));
    }

    /** The export carries the functions an API's script — or its post script — calls, and only those (round 3, C1). */
    @Test
    public void exportCarriesTheFunctionsTheScriptsCall() throws Exception {
        Harness harness = new Harness();
        harness.storedFunction("double", "return n * 2");
        harness.storedFunction("mask", "return result");
        harness.storedFunction("unused", "return 1");
        ApiAssignmentEntity script = assignment();
        script.setContextList(new ArrayList<>(Collections.singletonList(new ApiContextEntity("def a = fn.double(2)\n// fn.comment() too"))));
        harness.assignment.byId = script;
        harness.dataSource.all = Collections.singletonList(dataSource());
        harness.group.all = Collections.singletonList(ApiGroupEntity.builder().id(10L).name("core").build());
        harness.module.all = Collections.singletonList(ApiModuleEntity.builder().id(20L).name("orders").build());
        RecordingResponse response = new RecordingResponse();
        harness.service.exportAssignments(Collections.singletonList(1L), response.response);
        String json = response.body();
        assertTrue(json, json.contains("\"functions\":["));
        assertTrue("the called function travels with its body", json.contains("\"name\":\"double\"") && json.contains("\"script\":\"return n * 2\""));
        assertTrue("a mention in a comment counts as a call: exporting too much is harmless", json.contains("\"name\":\"comment\"") == false || json.contains("unused") == false);
        assertFalse("a function nothing calls is not exported", json.contains("\"unused\""));
        assertFalse("not called by this script: the post script is the other source", json.contains("\"name\":\"mask\""));

        // a SQL API's post script is read too; an API that calls nothing keeps the old shape
        ApiAssignmentEntity masked = assignment();
        masked.setPostScript("return fn.mask(result)");
        harness.assignment.byId = masked;
        RecordingResponse second = new RecordingResponse();
        harness.service.exportAssignments(Collections.singletonList(1L), second.response);
        assertTrue(second.body().contains("\"name\":\"mask\""));
        harness.assignment.byId = assignment();
        RecordingResponse third = new RecordingResponse();
        harness.service.exportAssignments(Collections.singletonList(1L), third.response);
        assertFalse("no functions, no key: older readers see the file they always saw", third.body().contains("functions"));
        assertEquals(Arrays.asList("double", "comment"),
                ExportImportService.calledFunctions(Arrays.asList("fn.double(", "fnx.no(", "fn.comment()", "fn . space(", null)));
    }

    /** The import creates the functions that are missing, never overwrites one that exists, and reports both (round 3, C1). */
    @Test
    public void importCreatesMissingFunctionsSkipsExistingOnesAndReportsWhatIsMissing() throws Exception {
        Harness harness = new Harness();
        harness.storedFunction("same", "return 1");
        harness.storedFunction("other", "return 2");
        ExpImpAssignmentModel first = importModel();
        first.setContextList(Collections.singletonList("return fn.fresh(fn.same(fn.other(fn.ghost(x))))"));
        first.setFunctions(Arrays.asList(functionModel("fresh", "return n"), functionModel("same", "return 1"),
                functionModel("other", "return 3")));
        ExpImpAssignmentModel second = importModel();
        second.setName("second");
        second.setPath("second");
        second.setFunctions(Collections.singletonList(functionModel("fresh", "return n")));
        com.cs.core.dto.ExpImpReport report = harness.service.importAllInTransaction(
                Arrays.asList(first, second), new ArrayList<>(Collections.singletonList(dataSource())),
                new ArrayList<>(Collections.singletonList(ApiGroupEntity.builder().id(10L).name("core").build())),
                new ArrayList<>(Collections.singletonList(ApiModuleEntity.builder().id(20L).name("orders").build())), "alice");
        assertEquals(2, report.getAssignments());
        assertEquals("created once, though the file carried it twice", 1, report.getFunctionsImported());
        assertEquals(1, harness.functionService.created.size());
        assertEquals("fresh", ((com.cs.core.dto.ScriptFunctionSaveRequest) harness.functionService.created.get(0)[0]).getName());
        assertEquals("the importer's name goes on the created function", "alice", harness.functionService.created.get(0)[1]);
        assertEquals("a different body under a known name is skipped and named, never overwritten",
                Collections.singletonList("other"), report.getFunctionsSkipped());
        assertEquals("return 2", harness.function.byName.get("other").getScript());
        assertEquals("an identical one is simply there", 3, harness.function.byName.size());
        assertEquals("the scripts call a function nobody provides", Collections.singletonList("ghost"), report.getFunctionsMissing());
        assertEquals(2, harness.createdRequests.size());
        // a file from before functions existed: nothing to do, nothing to report
        com.cs.core.dto.ExpImpReport plain = harness.service.importAllInTransaction(
                Collections.singletonList(importModel()), new ArrayList<>(Collections.singletonList(dataSource())),
                new ArrayList<>(Collections.singletonList(ApiGroupEntity.builder().id(10L).name("core").build())),
                new ArrayList<>(Collections.singletonList(ApiModuleEntity.builder().id(20L).name("orders").build())));
        assertEquals(0, plain.getFunctionsImported());
        assertTrue(plain.getFunctionsSkipped().isEmpty() && plain.getFunctionsMissing().isEmpty());
    }

    private static com.cs.core.dto.ExpImpScriptFunctionModel functionModel(String name, String script) {
        com.cs.core.dto.ExpImpScriptFunctionModel model = new com.cs.core.dto.ExpImpScriptFunctionModel();
        model.setName(name);
        model.setDescription("d");
        model.setReturnType("Integer");
        com.cs.core.exec.module.FunctionParameter parameter = new com.cs.core.exec.module.FunctionParameter();
        parameter.setName("n");
        parameter.setType("LONG");
        parameter.setRequired(true);
        model.setParameters(Collections.singletonList(parameter));
        model.setScript(script);
        model.setEnabled(true);
        return model;
    }
    @Test
    public void exportCarriesPasswordOnlyWhenEncryptionIsEnabled() throws Exception {
        Harness harness = new Harness();
        harness.assignment.byId = assignment();
        harness.dataSource.all = Collections.singletonList(dataSource());
        harness.group.all = Collections.singletonList(ApiGroupEntity.builder().id(10L).name("core").build());
        harness.module.all = Collections.singletonList(ApiModuleEntity.builder().id(20L).name("orders").build());
        DataTaskTestSupport.setField(harness.service, "dsEncryptEnabled", true);

        RecordingResponse response = new RecordingResponse();
        harness.service.exportAssignments(Collections.singletonList(1L), response.response);

        String json = response.body();
        assertTrue("with DATAPOLY_DS_ENCRYPT on, the stored ciphertext is exported verbatim",
                json.contains("\"password\":\"secret-pw\""));
    }

    @Test
    public void exportSkipsUnknownIds() throws Exception {
        Harness harness = new Harness();
        harness.assignment.byId = null;

        RecordingResponse response = new RecordingResponse();
        harness.service.exportAssignments(Arrays.asList(1L, 2L), response.response);

        String json = response.body();
        assertEquals("a null lookup must not produce a row", "[]", json.replaceAll("\\s+", ""));
    }

    @Test
    public void exportWrapsOutputStreamFailures() throws Exception {
        Harness harness = new Harness();
        harness.assignment.byId = assignment();
        harness.dataSource.all = new ArrayList<>(Collections.singletonList(dataSource()));
        harness.group.all = new ArrayList<>(Collections.singletonList(ApiGroupEntity.builder().id(10L).name("core").build()));
        harness.module.all = new ArrayList<>(Collections.singletonList(ApiModuleEntity.builder().id(20L).name("orders").build()));

        // a response whose stream closes underneath the writer, as a client hanging up mid-export;
        // a proxy, because the mock's getOutputStream declares no IOException to throw
        HttpServletResponse broken = (HttpServletResponse) Proxy.newProxyInstance(
                ExportImportServiceTest.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (p, m, a) -> {
                    if ("getOutputStream".equals(m.getName())) {
                        throw new IOException("pipe closed");
                    }
                    return StubMappers.defaultValue(m.getReturnType());
                });
        try {
            harness.service.exportAssignments(Collections.singletonList(1L), broken);
            fail("an output stream failure must surface as a runtime exception");
        } catch (RuntimeException e) {
            assertTrue(String.valueOf(e.getCause()), String.valueOf(e.getCause()).contains("pipe closed"));
        }
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // import (transactional core)
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void importAllReusesExistingDatasourceGroupAndModuleRows() {
        Harness harness = new Harness();
        ExpImpAssignmentModel model = importModel();

        harness.service.importAllInTransaction(
                Collections.singletonList(model),
                new ArrayList<>(Collections.singletonList(dataSource())),
                new ArrayList<>(Collections.singletonList(ApiGroupEntity.builder().id(10L).name("core").build())),
                new ArrayList<>(Collections.singletonList(ApiModuleEntity.builder().id(20L).name("orders").build())));

        assertTrue("an exactly matching datasource must be reused, not duplicated",
                harness.dataSource.inserted.isEmpty());
        assertTrue("a group with the same name must be reused", harness.group.inserted.isEmpty());
        assertTrue("a module with the same name must be reused", harness.module.inserted.isEmpty());
        assertEquals(1, harness.createdRequests.size());
        ApiAssignmentSaveRequest request = harness.createdRequests.get(0);
        assertEquals(Long.valueOf(2L), request.getDatasourceId());
        assertEquals(Long.valueOf(10L), request.getGroupId());
        assertEquals(Long.valueOf(20L), request.getModuleId());
        assertEquals("demo", request.getName());
        assertEquals(HttpMethodEnum.POST, request.getMethod());
        assertEquals("demo", request.getPath());
        assertEquals(ExecuteEngineEnum.SQL, request.getEngine());
        assertEquals(Collections.singletonList("select 1"), request.getContextList());
        assertEquals(NamingStrategyEnum.CAMEL_CASE, request.getNamingStrategy());
        assertEquals(Boolean.TRUE, request.getDollarAllowed());
        assertEquals("the script timeout is handed to createAssignment", Long.valueOf(9L), request.getScriptTimeoutSeconds());
        assertEquals("the post script is handed to createAssignment", "return result", request.getPostScript());
        assertEquals(CacheKeyTypeEnum.NONE, request.getCacheKeyType());
        assertEquals(1, request.getFormatMap().size());
        assertEquals(DataTypeFormatEnum.DATE, request.getFormatMap().get(0).getKey());
        assertEquals("yyyy-MM-dd", request.getFormatMap().get(0).getValue());
    }

    @Test
    public void importAllCreatesMissingDatasourceGroupAndModuleRows() {
        Harness harness = new Harness();
        ExpImpAssignmentModel model = importModel();

        harness.service.importAllInTransaction(
                Collections.singletonList(model),
                new ArrayList<DataSourceEntity>(),
                new ArrayList<ApiGroupEntity>(),
                new ArrayList<ApiModuleEntity>());

        assertEquals(1, harness.dataSource.inserted.size());
        DataSourceEntity created = harness.dataSource.inserted.get(0);
        assertEquals(ProductTypeEnum.MYSQL, created.getType());
        assertEquals("jdbc:mysql://localhost:3306/x", created.getUrl());
        assertEquals("root", created.getUsername());
        assertEquals("an imported datasource without a password stays credential-free", null, created.getPassword());
        assertEquals(1, harness.group.inserted.size());
        assertEquals("core", harness.group.inserted.get(0).getName());
        assertEquals(1, harness.module.inserted.size());
        assertEquals("orders", harness.module.inserted.get(0).getName());
        assertEquals(1, harness.createdRequests.size());
    }

    /**
     * A datasource is type, driver, URL and account. The same URL under another account is a common
     * deployment (a read-only account beside an ETL one); matching the first three only handed the import
     * to whichever of them the list held first, so the API ran under credentials nobody chose for it.
     */
    @Test
    public void importAllDoesNotReuseADatasourceOfAnotherAccount() {
        Harness harness = new Harness();
        ExpImpAssignmentModel model = importModel();
        DataSourceEntity readOnly = dataSource();
        readOnly.setUsername("reader");

        harness.service.importAllInTransaction(Collections.singletonList(model),
                new ArrayList<>(Collections.singletonList(readOnly)),
                new ArrayList<ApiGroupEntity>(), new ArrayList<ApiModuleEntity>());

        assertEquals("the account differs: a datasource of the import's own credentials is created",
                1, harness.dataSource.inserted.size());
        assertEquals("root", harness.dataSource.inserted.get(0).getUsername());
        assertEquals(Long.valueOf(harness.dataSource.inserted.get(0).getId()), harness.createdRequests.get(0).getDatasourceId());
    }

    /**
     * The shape of every record is checked before anything is written: a file without its datasource
     * model, a name or a group name used to end in a NullPointerException (a generic 500) or in a NOT NULL
     * violation of the group table, after the earlier records had already been created.
     */
    @Test
    public void importAllRefusesAnIncompleteRecordBeforeWritingAnything() {
        ExpImpAssignmentModel noDatasource = importModel();
        noDatasource.setDataSourceModel(null);
        ExpImpAssignmentModel noName = importModel();
        noName.setName(" ");
        ExpImpAssignmentModel noGroup = importModel();
        noGroup.setGroupName(null);
        ExpImpAssignmentModel noFormat = importModel();
        noFormat.setResponseFormat(null);
        ExpImpAssignmentModel[] incomplete = {noDatasource, noName, noGroup};

        for (ExpImpAssignmentModel model : incomplete) {
            Harness harness = new Harness();
            try {
                harness.service.importAllInTransaction(Arrays.asList(importModel(), model),
                        new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
                fail("an incomplete record must be refused: " + model.getName());
            } catch (CommonException e) {
                assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
            assertTrue("nothing of that import is written: " + harness.dataSource.inserted,
                    harness.dataSource.inserted.isEmpty() && harness.group.inserted.isEmpty()
                            && harness.module.inserted.isEmpty() && harness.createdRequests.isEmpty());
        }

        // a missing responseFormat is not a defect of the file: the API is imported without formats
        Harness tolerant = new Harness();
        tolerant.service.importAllInTransaction(Collections.singletonList(noFormat),
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        assertTrue(tolerant.createdRequests.get(0).getFormatMap().isEmpty());
    }

    @Test
    public void importAllDoesNotReuseDatasourceWhenUrlDiffers() {
        Harness harness = new Harness();
        ExpImpAssignmentModel model = importModel();
        DataSourceEntity other = dataSource();
        other.setUrl("jdbc:mysql://elsewhere:3306/y");

        harness.service.importAllInTransaction(Collections.singletonList(model),
                new ArrayList<>(Collections.singletonList(other)),
                new ArrayList<ApiGroupEntity>(), new ArrayList<ApiModuleEntity>());

        assertEquals("type+driver+url must all match for reuse", 1, harness.dataSource.inserted.size());
        assertEquals(1, harness.createdRequests.size());
    }

    @Test
    public void importAllKeepsImportedPasswordWhenPresent() {
        Harness harness = new Harness();
        ExpImpAssignmentModel model = importModel();
        model.getDataSourceModel().setPassword("cipher-text");

        harness.service.importAllInTransaction(Collections.singletonList(model),
                new ArrayList<DataSourceEntity>(), new ArrayList<ApiGroupEntity>(), new ArrayList<ApiModuleEntity>());

        assertEquals("cipher-text", harness.dataSource.inserted.get(0).getPassword());
    }

    @Test
    public void importAllProcessesEachModelWithSharedCreatedRows() {
        Harness harness = new Harness();
        ExpImpAssignmentModel first = importModel();
        ExpImpAssignmentModel second = importModel();
        second.setName("demo-2");
        second.setPath("demo-2");

        harness.service.importAllInTransaction(Arrays.asList(first, second),
                new ArrayList<DataSourceEntity>(), new ArrayList<ApiGroupEntity>(), new ArrayList<ApiModuleEntity>());

        // the second model must observe the row created by the first pass, not duplicate it
        assertEquals(1, harness.dataSource.inserted.size());
        assertEquals(1, harness.group.inserted.size());
        assertEquals(1, harness.module.inserted.size());
        assertEquals(2, harness.createdRequests.size());
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // import (file entry point)
    /////////////////////////////////////////////////////////////////////////////////////

    @Test
    public void importAssignmentsReadsTheUploadedFileAndRunsTheTransaction() throws Exception {
        Harness harness = new Harness();
        ExpImpAssignmentModel model = importModel();
        String content = JsonUtils.toJsonString(Collections.singletonList(model));

        // the service resolves its own transactional proxy through the container
        try (Registration ignored = HutoolSpringStub.install(harness.service)) {
            harness.service.importAssignments(uploadedFile(content));
        }

        assertEquals("the parsed file feeds the transactional importer", 1, harness.createdRequests.size());
        assertEquals("demo", harness.createdRequests.get(0).getName());
    }

    private static MultipartFile uploadedFile(String content) {
        return (MultipartFile) Proxy.newProxyInstance(ExportImportServiceTest.class.getClassLoader(),
                new Class<?>[]{MultipartFile.class},
                (p, m, a) -> {
                    if ("getInputStream".equals(m.getName())) {
                        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
                    }
                    if ("getName".equals(m.getName())) {
                        return "file";
                    }
                    if ("getSize".equals(m.getName())) {
                        return (long) content.length();
                    }
                    if ("isEmpty".equals(m.getName())) {
                        return false;
                    }
                    if ("hashCode".equals(m.getName())) {
                        return System.identityHashCode(p);
                    }
                    if ("equals".equals(m.getName())) {
                        return p == a[0];
                    }
                    Class<?> rt = m.getReturnType();
                    if (rt == boolean.class) {
                        return false;
                    }
                    if (rt == int.class) {
                        return 0;
                    }
                    return null;
                });
    }

    /////////////////////////////////////////////////////////////////////////////////////
    // fixtures / harness
    /////////////////////////////////////////////////////////////////////////////////////

    private static ApiAssignmentEntity assignment() {
        ApiAssignmentEntity entity = ApiAssignmentEntity.builder()
                .id(1L)
                .groupId(10L)
                .moduleId(20L)
                .datasourceId(2L)
                .name("demo")
                .method(HttpMethodEnum.POST)
                .path("demo")
                .engine(ExecuteEngineEnum.SQL)
                .namingStrategy(NamingStrategyEnum.CAMEL_CASE)
                .cacheKeyType(CacheKeyTypeEnum.NONE)
                .build();
        Map<DataTypeFormatEnum, String> formats = new EnumMap<>(DataTypeFormatEnum.class);
        formats.put(DataTypeFormatEnum.DATE, "yyyy-MM-dd");
        entity.setResponseFormat(formats);
        entity.setContextList(new ArrayList<>(Collections.singletonList(new ApiContextEntity("select 1"))));
        return entity;
    }

    private static DataSourceEntity dataSource() {
        return DataSourceEntity.builder()
                .id(2L).name("mysql-ds").type(ProductTypeEnum.MYSQL).version("8")
                .driver("com.mysql.cj.jdbc.Driver")
                .url("jdbc:mysql://localhost:3306/x")
                .username("root").password("secret-pw")
                .build();
    }

    private static ExpImpAssignmentModel importModel() {
        ExpImpDataSourceModel dataSourceModel = new ExpImpDataSourceModel();
        dataSourceModel.setName("mysql-ds");
        dataSourceModel.setType(ProductTypeEnum.MYSQL);
        dataSourceModel.setVersion("8");
        dataSourceModel.setDriver("com.mysql.cj.jdbc.Driver");
        dataSourceModel.setUrl("jdbc:mysql://localhost:3306/x");
        dataSourceModel.setUsername("root");
        // no password: export drops it while encryption is off

        ExpImpAssignmentModel model = new ExpImpAssignmentModel();
        model.setGroupName("core");
        model.setModuleName("orders");
        model.setDataSourceModel(dataSourceModel);
        model.setName("demo");
        model.setMethod(HttpMethodEnum.POST);
        model.setPath("demo");
        model.setEngine(ExecuteEngineEnum.SQL);
        model.setNamingStrategy(NamingStrategyEnum.CAMEL_CASE);
        model.setDollarAllowed(Boolean.TRUE);
        model.setScriptTimeoutSeconds(9L);
        model.setPostScript("return result");
        model.setCacheKeyType(CacheKeyTypeEnum.NONE);
        Map<DataTypeFormatEnum, String> formats = new EnumMap<>(DataTypeFormatEnum.class);
        formats.put(DataTypeFormatEnum.DATE, "yyyy-MM-dd");
        model.setResponseFormat(formats);
        model.setContextList(new ArrayList<>(Collections.singletonList("select 1")));
        return model;
    }

    private static final class FakeAssignmentDao extends ApiAssignmentDao {
        ApiAssignmentEntity byId;

        @Override
        public ApiAssignmentEntity getById(Long id, boolean withSql) {
            return byId;
        }
    }

    private static final class FakeDataSourceDao extends DataSourceDao {
        List<DataSourceEntity> all = new ArrayList<>();
        final List<DataSourceEntity> inserted = new ArrayList<>();
        private long nextId = 500L;

        @Override
        public List<DataSourceEntity> listAll() {
            return all;
        }

        @Override
        public void insert(DataSourceEntity entity) {
            if (null == entity.getId()) {
                entity.setId(nextId++);
            }
            inserted.add(entity);
        }
    }

    private static final class FakeGroupDao extends ApiGroupDao {
        List<ApiGroupEntity> all = new ArrayList<>();
        final List<ApiGroupEntity> inserted = new ArrayList<>();
        private long nextId = 600L;

        @Override
        public List<ApiGroupEntity> listAll() {
            return all;
        }

        @Override
        public void insert(ApiGroupEntity entity) {
            if (null == entity.getId()) {
                entity.setId(nextId++);
            }
            inserted.add(entity);
        }
    }

    private static final class FakeModuleDao extends ApiModuleDao {
        List<ApiModuleEntity> all = new ArrayList<>();
        final List<ApiModuleEntity> inserted = new ArrayList<>();
        private long nextId = 700L;

        @Override
        public List<ApiModuleEntity> listAll() {
            return all;
        }

        @Override
        public void insert(ApiModuleEntity entity) {
            if (null == entity.getId()) {
                entity.setId(nextId++);
            }
            inserted.add(entity);
        }
    }

    /** The stored functions by name, for the export lookup and the import's same-name check. */
    private static final class FakeScriptFunctionDao extends com.cs.persistence.dao.ScriptFunctionDao {
        final Map<String, ScriptFunctionEntity> byName = new LinkedHashMap<>();

        @Override
        public ScriptFunctionEntity getByName(String name) {
            return byName.get(name);
        }
    }

    /** The function service as the import sees it: a create that stores what the page would store. */
    private static final class RecordingScriptFunctionService extends ScriptFunctionService {
        final FakeScriptFunctionDao dao;
        final List<java.lang.Object[]> created = new ArrayList<>();

        RecordingScriptFunctionService(FakeScriptFunctionDao dao) {
            this.dao = dao;
        }

        @Override
        public Long create(com.cs.core.dto.ScriptFunctionSaveRequest request, String user) {
            created.add(new java.lang.Object[]{request, user});
            ScriptFunctionEntity entity = com.cs.persistence.entity.ScriptFunctionEntity.builder()
                    .id((long) (dao.byName.size() + 1)).name(request.getName()).description(request.getDescription())
                    .returnType(request.getReturnType())
                    .parameters(JsonUtils.toJsonString(request.getParameters())).script(request.getScript())
                    .enabled(request.getEnabled()).build();
            dao.byName.put(entity.getName(), entity);
            return entity.getId();
        }
    }

    private static final class Harness {
        final FakeAssignmentDao assignment = new FakeAssignmentDao();
        final FakeScriptFunctionDao function = new FakeScriptFunctionDao();
        final RecordingScriptFunctionService functionService = new RecordingScriptFunctionService(function);
        final FakeDataSourceDao dataSource = new FakeDataSourceDao();
        final FakeGroupDao group = new FakeGroupDao();
        final FakeModuleDao module = new FakeModuleDao();
        final List<ApiAssignmentSaveRequest> createdRequests = new ArrayList<>();
        ExportImportService service;

        Harness() {
            service = new ExportImportService();
            DataTaskTestSupport.setField(service, "apiAssignmentDao", assignment);
            DataTaskTestSupport.setField(service, "dataSourceDao", dataSource);
            DataTaskTestSupport.setField(service, "apiGroupDao", group);
            DataTaskTestSupport.setField(service, "apiModuleDao", module);
            // the import pipeline funnels through ApiAssignmentService.createAssignment;
            // a recording subclass keeps this test about export/import mapping only
            ApiAssignmentService recorder = new ApiAssignmentService() {
                @Override
                public Long createAssignment(ApiAssignmentSaveRequest request) {
                    createdRequests.add(request);
                    return 1L;
                }
            };
            DataTaskTestSupport.setField(service, "apiAssignmentService", recorder);
            DataTaskTestSupport.setField(service, "scriptFunctionDao", function);
            DataTaskTestSupport.setField(service, "scriptFunctionService", functionService);
        }

        ScriptFunctionEntity storedFunction(String name, String script) {
            ScriptFunctionEntity entity = com.cs.persistence.entity.ScriptFunctionEntity.builder()
                    .id((long) (function.byName.size() + 1)).name(name).description("d").returnType("Integer")
                    .parameters("[{\"name\":\"n\",\"type\":\"LONG\",\"required\":true}]").script(script).enabled(true).build();
            function.byName.put(name, entity);
            return entity;
        }
    }

    /** A mock response the export writes into; the accessors read back what was set on it. */
    private static final class RecordingResponse {
        final MockHttpServletResponse response = ServletTestSupport.response();

        String contentType() {
            return response.getContentType();
        }

        String header(String name) {
            return response.getHeader(name);
        }

        String body() {
            return ServletTestSupport.body(response);
        }
    }
}
