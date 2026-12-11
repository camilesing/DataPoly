// Use of this source code is governed by a BSD-style license
package com.cs.manager.controller;

import com.cs.common.datatask.DataTaskSink;
import com.cs.common.datatask.SinkRequest;
import com.cs.common.datatask.SinkSession;
import com.cs.common.dto.ItemParam;
import com.cs.common.dto.PageResult;
import com.cs.common.dto.ResultEntity;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.core.datatask.DataTaskService;
import com.cs.core.datatask.DataTaskSinkRegistry;
import com.cs.core.dto.*;
import com.cs.core.service.ApiAssignmentService;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.util.PageUtils;
import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.security.authorization.AuthorizationDeniedException;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.Assert.*;

/**
 * Every endpoint is a thin delegation over {@link DataTaskService}: the service result
 * (or plain success) is wrapped untouched, the submit user comes from the request
 * attribute the session interceptor set, and list is paged in the database (missing paging falls
 * back to the PageUtils defaults). The job search returns the page the service built (database
 * paging) untouched.
 */
public class DataTaskControllerTest {

    private static class StubService extends DataTaskService {
        DataTaskSaveRequest created;
        DataTaskSaveRequest updated;
        Long deleted;
        Long detailed;
        DataTaskRunRequest previewed;
        DataTaskRunRequest submitted;
        String submittedBy;
        Long jobViewed;
        Long cancelled;
        DataTaskSearchRequest listed;
        /** The page PageHelper armed when the service ran its search query. */
        Page<?> armedPage;
        /** When set, the stub answers like the PageHelper interceptor: a window of {@code dbRows} and {@code dbTotal}. */
        List<DataTaskBaseResponse> dbRows;
        long dbTotal;
        DataTaskJobSearchRequest jobsQueried;

        Long createResult = 1L;
        Map<String, Object> previewResult = new LinkedHashMap<>();
        Long submitResult = 8L;
        DataTaskDetailResponse detailResult = DataTaskDetailResponse.builder().build();
        List<DataTaskBaseResponse> listResult = new ArrayList<>();
        DataTaskJobView jobViewResult = DataTaskJobView.builder().build();
        PageResult<DataTaskJobView> jobViewsResult = pagedJobViews();

        @Override
        public Long create(DataTaskSaveRequest request) {
            created = request;
            return createResult;
        }

        @Override
        public void update(DataTaskSaveRequest request) {
            updated = request;
        }

        @Override
        public void delete(Long id) {
            deleted = id;
        }

        @Override
        public DataTaskDetailResponse detail(Long id) {
            detailed = id;
            return detailResult;
        }

        @Override
        @SuppressWarnings("unchecked")
        public List<DataTaskBaseResponse> list(DataTaskSearchRequest request) {
            listed = request;
            armedPage = PageHelper.getLocalPage();
            if (null != dbRows) {
                Page<DataTaskBaseResponse> window = (Page<DataTaskBaseResponse>) armedPage;
                window.setTotal(dbTotal);
                window.addAll(dbRows);
                return window;
            }
            return listResult;
        }

        @Override
        public Map<String, Object> preview(DataTaskRunRequest request) {
            previewed = request;
            return previewResult;
        }

        @Override
        public Long submit(DataTaskRunRequest request, String submittedBy) {
            submitted = request;
            this.submittedBy = submittedBy;
            return submitResult;
        }

        @Override
        public void cancel(Long jobId) {
            cancelled = jobId;
        }

        @Override
        public DataTaskJobView jobView(Long jobId) {
            jobViewed = jobId;
            return jobViewResult;
        }

        @Override
        public PageResult<DataTaskJobView> jobViews(DataTaskJobSearchRequest request) {
            jobsQueried = request;
            return jobViewsResult;
        }

        /** One job on page 2 of 41: lets the test tell the service's page from a fresh default. */
        private static PageResult<DataTaskJobView> pagedJobViews() {
            PageResult<DataTaskJobView> page = new PageResult<>();
            page.setData(Collections.singletonList(DataTaskJobView.builder().id(6L).build()));
            PageResult.Pagination pagination = new PageResult.Pagination();
            pagination.setPage(2);
            pagination.setTotal(41);
            pagination.setSize(20);
            page.setPagination(pagination);
            return page;
        }
    }

    private static class StubAssignmentService extends ApiAssignmentService {
        String parsedSql;

        @Override
        public List<SqlParamParseResponse> parseSqlParams(String sqlOrXml) {
            parsedSql = sqlOrXml;
            return Collections.singletonList(new SqlParamParseResponse("dt", Boolean.FALSE));
        }
    }

    /** ADMIN by default; a USER whenever a test turns {@code admin} off. */
    private static class StubPermissionService extends PermissionService {
        boolean admin = true;
        int adminChecks;

        @Override
        public void checkAdminCurrent() {
            adminChecks++;
            if (!admin) {
                throw new AuthorizationDeniedException("admin only");
            }
        }
    }

    private static class NamedSink implements DataTaskSink {
        private final String type;

        NamedSink(String type) {
            this.type = type;
        }

        @Override
        public String type() {
            return type;
        }

        @Override
        public SinkSession openSession(SinkRequest request) {
            throw new UnsupportedOperationException("not needed here");
        }
    }

    private StubService service;
    private StubAssignmentService assignmentService;
    private StubPermissionService permissionService;
    private DataTaskController controller;

    @Before
    public void setUp() {
        service = new StubService();
        assignmentService = new StubAssignmentService();
        permissionService = new StubPermissionService();
        controller = new DataTaskController();
        com.cs.core.datatask.DataTaskTestSupport.setField(controller, "dataTaskService", service);
        com.cs.core.datatask.DataTaskTestSupport.setField(controller, "permissionService", permissionService);
        com.cs.core.datatask.DataTaskTestSupport.setField(controller, "apiAssignmentService", assignmentService);
        com.cs.core.datatask.DataTaskTestSupport.setField(controller, "sinkRegistry",
                new DataTaskSinkRegistry(Arrays.<DataTaskSink>asList(
                        new NamedSink("oss"), new NamedSink("file"))));
    }

    private static HttpServletRequest requestWithUser(final Object username) {
        return (HttpServletRequest) Proxy.newProxyInstance(DataTaskControllerTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (p, m, a) -> {
                    if ("getAttribute".equals(m.getName())) {
                        return "username".equals(a[0]) ? username : null;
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

    @Test
    public void sinkTypesAreSortedRegistrations() {
        ResultEntity result = controller.sinkTypes();
        assertEquals(Integer.valueOf(0), result.getCode());
        assertEquals(Arrays.asList("file", "oss"), result.getData());
    }

    @Test
    public void parseDelegatesSqlAndUnwrapsList() {
        ResultEntity result = controller.parse("SELECT 1 WHERE dt = #{dt}");
        assertEquals("SELECT 1 WHERE dt = #{dt}", assignmentService.parsedSql);
        List<?> data = (List<?>) result.getData();
        assertEquals(1, data.size());
        assertEquals("dt", ((SqlParamParseResponse) data.get(0)).getName());
    }

    @Test
    public void createUpdateDeleteDetailDelegate() {
        DataTaskSaveRequest save = DataTaskSaveRequest.builder().name("t").build();
        assertEquals(Long.valueOf(1L), controller.create(save).getData());
        assertSame(save, service.created);

        ResultEntity updated = controller.update(save);
        assertEquals(Integer.valueOf(0), updated.getCode());
        assertSame(save, service.updated);

        ResultEntity deleted = controller.delete(3L);
        assertEquals(Integer.valueOf(0), deleted.getCode());
        assertEquals(Long.valueOf(3L), service.deleted);

        assertSame(service.detailResult, controller.detail(4L).getData());
        assertEquals(Long.valueOf(4L), service.detailed);
    }

    /**
     * Regression: enum content makes the manager read the business datasource (the admin-only
     * refresh endpoint, or the manager's own schedule through {@code refresh_cron}) and the values
     * come back through {@code detail} — so a USER holding DATA_TASK C or U must not store it.
     */
    @Test
    public void savingEnumContentIsAdminOnly() {
        permissionService.admin = false;

        DataTaskSaveRequest enumFlag = DataTaskSaveRequest.builder().name("t").build();
        enumFlag.setParams(Collections.singletonList(param("city", Boolean.TRUE)));
        try {
            controller.create(enumFlag);
            fail("a USER must not create a definition with an enum parameter");
        } catch (AuthorizationDeniedException expected) {
            // denied before anything reaches the service
        }
        assertNull(service.created);

        DataTaskSaveRequest schedule = DataTaskSaveRequest.builder().name("t").build();
        schedule.setEnumConfig("{\"refresh_cron\":\"@daily\"}");
        try {
            controller.update(schedule);
            fail("a USER must not store an enum refresh schedule");
        } catch (AuthorizationDeniedException expected) {
            // denied
        }
        assertNull(service.updated);

        // a malformed configuration is no way around the check either
        DataTaskSaveRequest broken = DataTaskSaveRequest.builder().name("t").build();
        broken.setEnumConfig("{\"distinct_sql_city\": 1}");
        try {
            controller.create(broken);
            fail("a USER must not store a malformed enum configuration");
        } catch (AuthorizationDeniedException expected) {
            // denied
        }
        assertEquals(3, permissionService.adminChecks);
    }

    @Test
    public void definitionsWithoutEnumContentStillNeedOnlyTheMatrixCell() {
        permissionService.admin = false;

        DataTaskSaveRequest plain = DataTaskSaveRequest.builder().name("t").build();
        plain.setParams(Collections.singletonList(param("city", null)));
        // an edit form may echo an empty configuration for a definition without enums
        plain.setEnumConfig("{}");
        assertEquals(Long.valueOf(1L), controller.create(plain).getData());
        assertSame(plain, service.created);

        controller.update(plain);
        assertSame(plain, service.updated);
        assertEquals(0, permissionService.adminChecks);
    }

    @Test
    public void adminCanSaveEnumContent() {
        DataTaskSaveRequest request = DataTaskSaveRequest.builder().name("t").build();
        request.setParams(Collections.singletonList(param("city", Boolean.TRUE)));
        request.setEnumConfig("{\"refresh_cron\":\"@daily\"}");

        assertEquals(Long.valueOf(1L), controller.create(request).getData());
        assertSame(request, service.created);

        controller.update(request);
        assertSame(request, service.updated);
        assertEquals(2, permissionService.adminChecks);
    }

    private static ItemParam param(String name, Boolean isEnum) {
        ItemParam param = new ItemParam();
        param.setName(name);
        param.setType(ParamTypeEnum.STRING);
        param.setIsEnum(isEnum);
        return param;
    }

    @After
    public void releaseArmedPage() {
        // the stub runs no MyBatis query, so nothing clears the page PageHelper armed on this thread
        PageHelper.clearPage();
    }

    /**
     * The list is paged in the database: the paging of the request is what PageHelper arms for the
     * service's search query, a missing page or size falls back to the PageUtils defaults (not the
     * whole table), and the window the query returned is handed back untouched.
     */
    @Test
    public void listIsPagedByTheDatabaseAndMissingPagingTakesTheDefaults() {
        controller.list(new DataTaskSearchRequest());
        assertNotNull("the list query must be paged", service.armedPage);
        assertEquals(1, service.armedPage.getPageNum());
        assertEquals(PageUtils.MAX_PAGE_SIZE, service.armedPage.getPageSize());

        // page 2 of 41 rows: only that window crossed the database
        service.dbTotal = 41L;
        service.dbRows = Collections.singletonList(DataTaskBaseResponse.builder().id(21L).build());
        DataTaskSearchRequest paged = new DataTaskSearchRequest();
        paged.setPage(2);
        paged.setSize(20);
        PageResult<DataTaskBaseResponse> result = controller.list(paged);

        assertSame(paged, service.listed);
        assertEquals(2, service.armedPage.getPageNum());
        assertEquals(20, service.armedPage.getPageSize());
        assertEquals(1, result.getData().size());
        assertEquals(Long.valueOf(21L), result.getData().get(0).getId());
        assertEquals(41, result.getPagination().getTotal());
        assertEquals(2, result.getPagination().getPage());
        assertEquals(20, result.getPagination().getSize());
    }

    /** A size above the PageUtils cap is cut to the cap before it reaches the query. */
    @Test
    public void listCapsAnOversizedPageBeforeTheQuery() {
        DataTaskSearchRequest request = new DataTaskSearchRequest();
        request.setPage(1);
        request.setSize(PageUtils.MAX_PAGE_SIZE * 10);
        controller.list(request);

        assertEquals(PageUtils.MAX_PAGE_SIZE, service.armedPage.getPageSize());
    }

    /**
     * The enabled flag is not a column of the search query: the service filters it in memory
     * afterwards, so an enabled-filtered request still pages after that filter (in memory) — a
     * LIMIT before it would hand back short pages and a total of the unfiltered rows.
     */
    @Test
    public void enabledFilterKeepsPagingAfterTheInMemoryFilter() {
        service.listResult = new ArrayList<>(Arrays.asList(
                DataTaskBaseResponse.builder().id(1L).build(),
                DataTaskBaseResponse.builder().id(2L).build()));

        DataTaskSearchRequest request = new DataTaskSearchRequest();
        request.setEnabled(true);
        request.setPage(2);
        request.setSize(1);
        PageResult<DataTaskBaseResponse> slice = controller.list(request);

        assertNull("no database page may be armed before an in-memory filter", service.armedPage);
        assertEquals(1, slice.getData().size());
        assertEquals(Long.valueOf(2L), slice.getData().get(0).getId());
        assertEquals(2, slice.getPagination().getTotal());
        assertEquals(2, slice.getPagination().getPage());
        assertEquals(1, slice.getPagination().getSize());
    }

    @Test
    public void previewPassesTheViewThrough() {
        service.previewResult.put("rows", Collections.emptyList());
        DataTaskRunRequest request = DataTaskRunRequest.builder().defId(1L).build();

        ResultEntity result = controller.preview(request);

        assertSame(service.previewResult, result.getData());
        assertSame(request, service.previewed);
    }

    @Test
    public void submitUsesTheSessionUsernameOrNull() {
        DataTaskRunRequest request = DataTaskRunRequest.builder().defId(1L).build();

        assertEquals(Long.valueOf(8L), controller.submit(request, requestWithUser("alice")).getData());
        assertSame(request, service.submitted);
        assertEquals("alice", service.submittedBy);

        controller.submit(request, requestWithUser(null));
        assertNull("missing attribute must not become the string 'null'", service.submittedBy);
    }

    @Test
    public void jobAndJobsAndCancelDelegate() {
        assertSame(service.jobViewResult, controller.job(6L).getData());
        assertEquals(Long.valueOf(6L), service.jobViewed);

        DataTaskJobSearchRequest search = new DataTaskJobSearchRequest();
        PageResult<DataTaskJobView> jobs = controller.jobs(search);
        // the page the service resolved in the database is handed back as it is — not re-paged
        // in memory from whatever paging the request carried (here: none)
        assertSame(service.jobViewsResult, jobs);
        assertEquals(Long.valueOf(6L), jobs.getData().get(0).getId());
        assertEquals(41, jobs.getPagination().getTotal());
        assertEquals(2, jobs.getPagination().getPage());
        assertEquals(20, jobs.getPagination().getSize());
        assertSame(search, service.jobsQueried);

        ResultEntity cancel = controller.cancel(6L);
        assertEquals(Integer.valueOf(0), cancel.getCode());
        assertEquals(Long.valueOf(6L), service.cancelled);
    }
}
