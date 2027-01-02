// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.controller;

import com.cs.common.consts.Constants;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.manager.security.RequirePermission;
import com.cs.common.dto.*;
import com.cs.common.enums.*;
import com.cs.core.dto.*;
import com.cs.core.service.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.cs.core.exec.debug.DebugEvent;
import com.cs.core.exec.debug.DebugSession;
import com.cs.core.exec.debug.DebugSessionRegistry;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

@Tag(name = "API配置接口")
// Class-level @Validated keeps this controller behind the method-validation proxy, which is what enforces
// the parameter constraints below (e.g. @NotEmpty on the export body): it answers ConstraintViolationException,
// and ExceptionController maps that to an invalid argument. The annotation also switches Spring MVC's built-in
// method validation off for this class (HandlerMethod.MethodValidationInitializer#checkArguments returns false
// for a @Validated class); that built-in path raises HandlerMethodValidationException, and only for a controller
// without the annotation. Both paths end in a 400. The annotation stays so that the constraints do not depend
// on whether the built-in validation happens to trigger.
@Validated
@RestController
@RequestMapping(value = Constants.MANAGER_API_V1 + "/assignment")
public class ApiAssignmentController {

    @Resource
    private ApiAssignmentService apiAssignmentService;
    @Resource
    private ExportImportService exportImportService;

    @Operation(summary = "获取自动提示列表")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/completions", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity completions() {
        return ResultEntity.success(apiAssignmentService.completions());
    }

    @Operation(summary = "脚本补全:白名单包的 public 类")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/script/classes", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity scriptClasses(@RequestParam(value = "package", required = false) String packageName) {
        // the names the sandbox admits and nothing else: no script text travels
        return ResultEntity.success(com.cs.core.exec.engine.impl.ScriptClassCatalog.classesIn(packageName));
    }

    @Operation(summary = "脚本补全:一个类的 public 成员")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/script/class", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity scriptClass(@RequestParam("name") String name) {
        return ResultEntity.success(com.cs.core.exec.engine.impl.ScriptClassCatalog.membersOf(name));
    }

    @Operation(summary = "响应属性命名策略")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/response-naming-strategy", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity responseNamingStrategy() {
        return ResultEntity.success(
                Arrays.stream(NamingStrategyEnum.values())
                        .map(
                                e ->
                                        NameValueBaseResponse.builder()
                                                .key(e.name())
                                                .value(e.getDescription())
                                                .build()
                        ).collect(Collectors.toList())
        );
    }

    @Operation(summary = "响应数据类型格式")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/response-type-format", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity responseTypeFormat() {
        return ResultEntity.success(
                Arrays.stream(DataTypeFormatEnum.values())
                        .map(
                                e ->
                                        NameValueRemarkResponse.builder()
                                                .key(e.name())
                                                .value(e.getDefault())
                                                .remark(e.getRemark())
                                                .build()
                        ).collect(Collectors.toList())
        );
    }

    @Operation(summary = "获取SQL中的入参列表")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/parse", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity parse(@RequestParam("sql") String sql) {
        return ResultEntity.success(apiAssignmentService.parseSqlParams(sql));
    }

    @Operation(summary = "校验脚本(编译与沙箱检查,不执行)")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/script/validate", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity validateScript(@RequestParam("script") String script) {
        return ResultEntity.success(apiAssignmentService.validateScript(script));
    }

    @Operation(summary = "调试API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/debug", produces = MediaType.APPLICATION_JSON_VALUE)
    public void debug(@Valid @RequestBody ApiDebugExecuteRequest request, HttpServletResponse response,
                      HttpServletRequest servletRequest) throws IOException {
        // the caller's name reaches the service: the debug session the request names is handed out to its owner only
        Object username = servletRequest.getAttribute("username");
        apiAssignmentService.debugExecute(request, response, null == username ? null : username.toString());
    }

    // ------------------------------------------------------------------ debug sessions (B2)

    @Operation(summary = "打开调试会话")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/debug/session", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity openDebugSession(HttpServletRequest request) {
        Object username = request.getAttribute("username");
        DebugSession session = DebugSessionRegistry.getInstance().open(null == username ? null : username.toString());
        Map<String, Object> answer = new HashMap<>();
        answer.put("sessionId", session.getId());
        return ResultEntity.success(answer);
    }

    @Operation(summary = "读调试会话的事件(seq之后)")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @GetMapping(value = "/debug/session/{id}/events", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity debugSessionEvents(@PathVariable("id") String id,
                                           @RequestParam(value = "seq", required = false, defaultValue = "0") long seq,
                                           @RequestParam(value = "limit", required = false, defaultValue = "500") int limit,
                                           HttpServletRequest request) {
        DebugSession session = own(id, request);
        Map<String, Object> answer = new HashMap<>();
        answer.put("sessionId", session.getId());
        answer.put("state", session.getState().name());
        answer.put("seq", session.lastSeq());
        answer.put("truncated", session.wasTruncated());
        answer.put("events", session.eventsAfter(seq, Math.max(1, Math.min(limit, DebugSession.MAX_EVENTS))));
        return ResultEntity.success(answer);
    }

    @Operation(summary = "停止调试会话的执行")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/debug/session/{id}/stop", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity stopDebugSession(@PathVariable("id") String id, HttpServletRequest request) {
        DebugSession session = own(id, request);
        Map<String, Object> answer = new HashMap<>();
        answer.put("sessionId", session.getId());
        answer.put("stopping", session.stop());
        answer.put("state", session.getState().name());
        return ResultEntity.success(answer);
    }

    // ------------------------------------------------------------------ the event stream (round 3, C3, decision ⑥ A)

    /** The stream outlives the script's own bound by a minute: the terminal event is still the stream's to deliver. */
    @org.springframework.beans.factory.annotation.Value("${datapoly.script.timeout-seconds:60}")
    private long scriptTimeoutSeconds;

    /** A comment line this often, so proxies and browsers keep an idle stream open (a long step, a slow SQL). */
    static final long KEEP_ALIVE_MILLIS = 15_000L;

    private static final java.util.concurrent.ScheduledExecutorService KEEP_ALIVE =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "debug-stream-keep-alive");
                thread.setDaemon(true);
                return thread;
            });

    @Operation(summary = "取事件流的一次性票据(EventSource 不能带请求头;30 秒内单次有效)")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.X)
    @PostMapping(value = "/debug/session/{id}/events/ticket", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity debugSessionTicket(@PathVariable("id") String id, HttpServletRequest request) {
        DebugSession session = own(id, request);
        String ticket = DebugSessionRegistry.getInstance().issueTicket(id, session.getUser());
        if (null == ticket) {
            throw new com.cs.common.exception.CommonException(
                    com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.debug.session.not.found");
        }
        Map<String, Object> answer = new HashMap<>();
        answer.put("ticket", ticket);
        answer.put("expiresInSeconds", DebugSessionRegistry.TICKET_MILLIS / 1000);
        return ResultEntity.success(answer);
    }

    /**
     * The trace as a server-sent event stream: every event as it is added, {@code id} its seq (a reconnect's
     * Last-Event-ID, or {@code after}, resumes after it), a {@code state} event when the run is over, then the
     * stream ends. Opened with a ticket (single use): the stream path is outside the session token's reach, since
     * an EventSource sends no headers. A ticket that is unknown, spent, expired or for another session is refused.
     */
    @Operation(summary = "调试会话的事件流(SSE;票据在 query;Last-Event-ID 或 after 续传;终态后结束)")
    @GetMapping(value = "/debug/session/{id}/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter debugSessionStream(
            @PathVariable("id") String id, @RequestParam("ticket") String ticket,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
            @RequestParam(value = "after", required = false, defaultValue = "0") long after,
            HttpServletResponse response) {
        DebugSessionRegistry registry = DebugSessionRegistry.getInstance();
        DebugSession session = registry.redeemTicket(id, ticket);
        if (null == session) {
            throw new com.cs.common.exception.CommonException(
                    com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.debug.ticket.invalid");
        }
        // nginx and friends must not buffer the stream (build-deploy.md says so too)
        response.setHeader("X-Accel-Buffering", "no");
        long from = Math.max(after, lastEventId == null || lastEventId.isBlank() ? 0L : parseSeq(lastEventId));
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter =
                new org.springframework.web.servlet.mvc.method.annotation.SseEmitter((scriptTimeoutSeconds + 60L) * 1000L);
        java.util.concurrent.atomic.AtomicBoolean open = new java.util.concurrent.atomic.AtomicBoolean(true);
        DebugSession.Follower[] holder = new DebugSession.Follower[1];
        Runnable finish = () -> {
            if (!open.compareAndSet(true, false)) {
                return;
            }
            session.unfollow(holder[0]);
            try {
                emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().name("state")
                        .data(com.cs.persistence.util.JsonUtils.toJsonString(Collections.singletonMap("state", session.getState().name())),
                                MediaType.APPLICATION_JSON));
            } catch (Exception ignored) {
                // the reader is gone; completing below is all that is left
            }
            emitter.complete();
        };
        holder[0] = new DebugSession.Follower() {
            @Override
            public void onEvent(DebugEvent event) {
                send(emitter, event, open, finish);
            }

            @Override
            public void onEnd() {
                finish.run();
            }
        };
        emitter.onCompletion(() -> open.set(false));
        emitter.onTimeout(() -> {
            open.set(false);
            session.unfollow(holder[0]);
            emitter.complete();
        });
        emitter.onError(throwable -> open.set(false));
        // following first, replaying second: an event that lands in between is sent twice, and the reader
        // keeps one (it merges by seq)
        session.follow(holder[0]);
        for (DebugEvent event : session.eventsAfter(from, DebugSession.MAX_EVENTS)) {
            send(emitter, event, open, finish);
        }
        if (session.isTerminal()) {
            finish.run();
            return emitter;
        }
        java.util.concurrent.ScheduledFuture<?> keepAlive = KEEP_ALIVE.scheduleAtFixedRate(() -> {
            try {
                emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event().comment("keep-alive"));
            } catch (Exception e) {
                finish.run();
            }
        }, KEEP_ALIVE_MILLIS, KEEP_ALIVE_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS);
        emitter.onCompletion(() -> keepAlive.cancel(false));
        return emitter;
    }

    private static long parseSeq(String text) {
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** One event as an SSE frame: the seq as id, the kind as the event name, the event as JSON. */
    private static void send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter, DebugEvent event,
                             java.util.concurrent.atomic.AtomicBoolean open, Runnable finish) {
        if (!open.get()) {
            return;
        }
        try {
            emitter.send(org.springframework.web.servlet.mvc.method.annotation.SseEmitter.event()
                    .id(String.valueOf(event.getSeq())).name(event.getKind())
                    .data(com.cs.persistence.util.JsonUtils.toJsonString(event), MediaType.APPLICATION_JSON));
        } catch (Exception e) {
            // the reader went away: the stream is over, the session forgets it
            finish.run();
        }
    }

    /** The session of the caller: not found, gone, or someone else's — all the same refusal. */
    private static DebugSession own(String id, HttpServletRequest request) {
        Object username = request.getAttribute("username");
        DebugSession session = DebugSessionRegistry.getInstance().get(id, null == username ? null : username.toString());
        if (null == session) {
            throw new com.cs.common.exception.CommonException(
                    com.cs.common.exception.ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.debug.session.not.found");
        }
        return session;
    }

    @Operation(summary = "添加API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.C)
    @PostMapping(value = "/create", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity create(@Valid @RequestBody ApiAssignmentSaveRequest request) {
        Long id = apiAssignmentService.createAssignment(request);
        return ResultEntity.success(id);
    }

    @Operation(summary = "更新API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PostMapping(value = "/update", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity update(@Valid @RequestBody ApiAssignmentSaveRequest request) {
        apiAssignmentService.updateAssignment(request);
        return ResultEntity.success();
    }

    @Operation(summary = "查看API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @GetMapping(value = "/detail/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity detail(@PathVariable("id") Long id) {
        return ResultEntity.success(apiAssignmentService.detailAssignment(id));
    }

    @Operation(summary = "删除API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.D)
    @DeleteMapping(value = "/delete/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity delete(@PathVariable("id") Long id) {
        apiAssignmentService.deleteAssignment(id);
        return ResultEntity.success();
    }

    @Operation(summary = "查询API配置列表")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @PostMapping(value = "/list", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<ApiAssignmentBaseResponse> listAll(@RequestBody AssignmentSearchRequest request) {
        return apiAssignmentService.listAll(request);
    }

    @Operation(summary = "脚本/SQL 内容检索")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @PostMapping(value = "/search-content", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity searchContent(@Valid @RequestBody com.cs.core.dto.ApiContentSearchRequest request) {
        return ResultEntity.success(apiAssignmentService.searchContent(request));
    }

    @Operation(summary = "上线接口搜索")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @PostMapping(value = "/search", produces = MediaType.APPLICATION_JSON_VALUE)
    public PageResult<ApiAssignmentBaseResponse> search(@RequestBody ApiOnlineSearchRequest request) {
        return apiAssignmentService.search(request);
    }

    @Operation(summary = "批量更新授权组")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PostMapping(value = "/group/{groupId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity updateGroup(@PathVariable("groupId") Long groupId, @RequestBody List<Long> ids) {
        apiAssignmentService.updateGroup(groupId, ids);
        return ResultEntity.success();
    }

    @Operation(summary = "发布版本")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PutMapping(value = "/publish", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity publish(@Valid @RequestBody AssignmentPublishRequest request) {
        apiAssignmentService.publish(request);
        return ResultEntity.success();
    }

    @Operation(summary = "上线")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PutMapping(value = "/deploy/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity deploy(@PathVariable("id") Long id,
                               @RequestParam(value = "commitId", required = false) Long commitId) {
        apiAssignmentService.deployAssignment(id, commitId);
        return ResultEntity.success();
    }

    @Operation(summary = "下线")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.U)
    @PutMapping(value = "/retire/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity retire(@PathVariable("id") Long id) {
        apiAssignmentService.retireAssignment(id);
        return ResultEntity.success();
    }

    @Operation(summary = "批量导出API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.R)
    @PostMapping(value = "/export", produces = MediaType.APPLICATION_JSON_VALUE)
    public void exportAssignments(@Valid @NotEmpty @RequestBody List<Long> ids, HttpServletResponse response) {
        exportImportService.exportAssignments(ids, response);
    }

    @Operation(summary = "批量导入API配置")
    @RequirePermission(module = PermissionModule.API, action = PermissionAction.C)
    @PostMapping(value = "/import", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResultEntity<com.cs.core.dto.ExpImpReport> importAssignments(@RequestPart(value = "file") MultipartFile file,
                                                                        HttpServletRequest request) throws IOException {
        Object username = request.getAttribute("username");
        return ResultEntity.success(exportImportService.importAssignments(file, null == username ? null : username.toString()));
    }
}
