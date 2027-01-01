// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.servlet;

import cn.hutool.core.exceptions.ExceptionUtil;
import cn.hutool.core.thread.ExecutorBuilder;
import com.cs.common.auth.ClientAccount;
import com.cs.common.auth.ClientAuthenticationContext;
import com.cs.common.auth.ClientAuthenticator;
import com.cs.common.consts.Constants;
import com.cs.common.enums.DurationTimeEnum;
import com.cs.common.enums.HttpMethodEnum;
import com.cs.common.exception.*;
import com.cs.common.service.FlowControlLease;
import com.cs.common.service.FlowControlManger;
import com.cs.common.util.*;
import com.cs.core.auth.ClientAuthenticators;
import com.cs.core.exec.*;
import com.cs.core.exec.logger.RequestParamLogger;
import com.cs.core.exec.module.ScriptResponseOverride;
import com.cs.core.executor.UnifyAlarmOpsService;
import com.cs.core.util.*;
import com.cs.core.util.ServletUtils;
import com.cs.persistence.dao.ApiOnlineDao;
import com.cs.persistence.entity.*;
import com.cs.persistence.mapper.AccessRecordMapper;
import com.google.common.base.Charsets;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Component;

import jakarta.annotation.Resource;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy;

@Slf4j
@Component
public class AuthenticationFilter implements Filter {

    private static final ExecutorService alarmExecutor = ExecutorBuilder.create()
            .setCorePoolSize(Runtime.getRuntime().availableProcessors())
            .setMaxPoolSize(5 * Runtime.getRuntime().availableProcessors())
            .useArrayBlockingQueue(8912)
            .setHandler(new CallerRunsPolicy())
            .build();

    @Resource
    private ApiOnlineDao apiOnlineDao;
    @Resource
    private ExecutorMetadataCache executorMetadataCache;
    @Resource
    private FlowControlManger flowControlManger;
    @Resource
    private ClientTokenService clientTokenService;
    @Resource
    private ClientAuthenticators clientAuthenticators;
    @Resource
    private ClientAccountLookup clientAccountLookup;
    @Resource
    private AccessRecordMapper accessRecordMapper;
    @Resource
    private UnifyAlarmOpsService unifyAlarmOpsService;

    /** Upper bound for a request body buffered for a signature-based authenticator. */
    @Value("${datapoly.auth.max-body-bytes:1048576}")
    private int maxAuthBodyBytes = 1048576;

    @Override
    public void doFilter(ServletRequest req, ServletResponse resp, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) resp;
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(Charsets.UTF_8.name());
        // The servlet mapping /api/* also matches the bare /api, and the URI carries the context
        // path when one is configured: strip what precedes the prefix and let a remainder that is
        // too short fall through to the "path not exists" answer instead of an index-out-of-bounds.
        String requestUri = Optional.ofNullable(request.getRequestURI()).orElse("");
        String contextPath = request.getContextPath();
        if (null != contextPath && !contextPath.isEmpty() && requestUri.startsWith(contextPath)) {
            requestUri = requestUri.substring(contextPath.length());
        }
        String path = requestUri.length() > Constants.API_PATH_PREFIX.length() + 2
                ? requestUri.substring(Constants.API_PATH_PREFIX.length() + 2) : "";
        HttpMethodEnum method = HttpMethodEnum.of(request.getMethod().toUpperCase());
        if (null == method) {
            // PATCH, OPTIONS, TRACE...: no definition can exist for them and the servlet answers 405 itself,
            // so they are turned away before anything is looked up, authenticated, counted or recorded — an
            // OPTIONS probe used to run the whole authentication of the GET on the same path and consume a
            // one-shot token
            ResponseWriteUtils.writeError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED,
                    ResponseErrorCode.ERROR_METHOD_NOT_ALLOWED, request.getMethod().toUpperCase());
            return;
        }
        // Local short-TTL metadata cache (A2): deploys/offlines take effect within one TTL at most; negative results (404 path) are also cached
        ApiAssignmentEntity apiConfigEntity = executorMetadataCache.getApiAssignment(method, path,
                () -> apiOnlineDao.getByUk(method, path));
        if (null == apiConfigEntity) {
            String message = String.format("/%s/%s[%s]", Constants.API_PATH_PREFIX, path, method.name());
            ResponseWriteUtils.writeError(response, HttpServletResponse.SC_NOT_FOUND,
                    ResponseErrorCode.ERROR_PATH_NOT_EXISTS, message);
            log.warn("Request path not exists: {}", message);
            return;
        }

        try {
            ApiAssignmentCache.set(apiConfigEntity);

            if (Boolean.TRUE.equals(apiConfigEntity.getFlowStatus())) {
                String resourceName = Constants.getResourceName(method.name(), path);
                // null lease = blocked, the 429 response is already written
                FlowControlLease lease = flowControlManger.checkFlowControl(resourceName, response);
                if (null != lease) {
                    try (lease) {
                        doAuthenticationFilter(chain, request, response, apiConfigEntity);
                    }
                }
            } else {
                doAuthenticationFilter(chain, request, response, apiConfigEntity);
            }
        } finally {
            ApiAssignmentCache.remove();
        }
    }

    private void doAuthenticationFilter(FilterChain chain, HttpServletRequest request, HttpServletResponse response,
                                        ApiAssignmentEntity apiConfigEntity) throws IOException {
        AccessRecordEntity accessRecordEntity = AccessRecordEntity.builder()
                .path(fit(request.getRequestURI(), COLUMN_PATH))
                .status(HttpStatus.OK.value())
                .duration(System.currentTimeMillis())
                .ipAddr(fit(ServletUtils.getIpAddr(), COLUMN_IP))
                .userAgent(fit(ServletUtils.getUserAgent(), COLUMN_USER_AGENT))
                .apiId(apiConfigEntity.getId())
                .executorAddr(InetUtils.getLocalIpStr())
                .gatewayAddr(fit(request.getHeader(Constants.REQUEST_HEADER_GATEWAY_IP), COLUMN_ADDR))
                .build();

        String path = apiConfigEntity.getPath();
        HttpMethodEnum method = apiConfigEntity.getMethod();

        try {
            HttpServletRequest effectiveRequest = request;
            if (!Boolean.TRUE.equals(apiConfigEntity.getOpen())) {
                ClientAuthenticationContext authContext = new ClientAuthenticationContextImpl(
                        effectiveRequest, path, clientAccountLookup::findByAppKey);
                ClientAuthenticator authenticator = clientAuthenticators.select(authContext);
                if (null == authenticator) {
                    throw new UnAuthorizedException("Need credentials.");
                }
                if (authenticator.requiresRequestBody()
                        && StringUtils.startsWithIgnoreCase(effectiveRequest.getContentType(), "multipart/")) {
                    // The cached-body wrapper below drains the stream before the container could parse it,
                    // so a multipart upload would reach the API with its parts missing — silently. Refuse
                    // the combination instead of running the API against an empty upload.
                    throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                            "auth.body.multipart.unsupported");
                }
                if (authenticator.requiresRequestBody()) {
                    CachedBodyHttpServletRequest cachedRequest =
                            new CachedBodyHttpServletRequest(effectiveRequest, maxAuthBodyBytes);
                    effectiveRequest = cachedRequest;
                    authContext = new ClientAuthenticationContextImpl(
                            cachedRequest, path, clientAccountLookup::findByAppKey, cachedRequest);
                }
                String appKey = authenticate(authenticator, authContext);
                ClientAccount account = authContext.client(appKey);
                if (null == account
                        || !ClientAuthenticator.normalizeType(account.getAuthType())
                        .equals(ClientAuthenticator.normalizeType(authenticator.type()))) {
                    log.warn("Client authentication type mismatch: appKey [{}], configured [{}], used [{}], path [{}]",
                            appKey, null == account ? null : account.getAuthType(), authenticator.type(), path);
                    throw new UnAuthorizedException("Invalid credentials.");
                }
                accessRecordEntity.setClientKey(appKey);
                verifyClientUsable(account, authenticator, path);
                boolean verify = clientTokenService.verifyAuthGroup(appKey, apiConfigEntity.getGroupId());
                if (!verify) {
                    log.error("Failed verify group for appKey [{}], path [{}].", appKey, path);
                    String message = String.format("/%s/%s[%s]", Constants.API_PATH_PREFIX, path, method.name());
                    // NOTE the explicit Object[]: a bare String binds to the defaultMessage overload and {0} stays
                    throw new UnPermissionException(I18nUtils.getMessage("auth.no.permission", new Object[]{message}));
                }
            }
            chain.doFilter(effectiveRequest, response);
        } catch (UnAuthorizedException e) {
            accessRecordEntity.setException(e.getMessage());
            accessRecordEntity.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            ResponseWriteUtils.writeError(response, HttpServletResponse.SC_UNAUTHORIZED,
                    ResponseErrorCode.ERROR_TOKEN_EXPIRED, e.getMessage());
        } catch (UnPermissionException e) {
            accessRecordEntity.setException(e.getMessage());
            accessRecordEntity.setStatus(HttpServletResponse.SC_FORBIDDEN);
            ResponseWriteUtils.writeError(response, HttpServletResponse.SC_FORBIDDEN,
                    ResponseErrorCode.ERROR_ACCESS_FORBIDDEN, e.getMessage());
        } catch (CommonException e) {
            // Business exceptions map to real HTTP status codes by error code (400/404/429 etc.), no longer always 500
            accessRecordEntity.setException(e.getMessage());
            int status = e.getCode().getHttpStatus();
            accessRecordEntity.setStatus(status);
            ResponseWriteUtils.writeError(response, status, e.getCode(), e.getMessage());
        } catch (Throwable t) {
            // Raw exception/stack traces go to logs and access_record only; the response body carries a generic message (H1)
            String exception = (null != t.getMessage()) ? t.getMessage() : ExceptionUtil.stacktraceToString(t, 100);
            log.error("Internal error while processing request: {}", Constants.getResourceName(method.name(), path), t);
            accessRecordEntity.setException(exception);
            accessRecordEntity.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            ResponseWriteUtils.writeError(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    ResponseErrorCode.ERROR_INTERNAL_ERROR,
                    I18nUtils.getMessage("exception.ERROR_INTERNAL_ERROR"));
        } finally {
            final long accessTime = accessRecordEntity.getDuration();
            final int httpStatus = response.getStatus();
            // a status the script set itself through resp.status / resp.redirect is its answer to the caller, not a
            // failure of the API: recorded with that status, never alarmed (HttpApiServlet publishes the override)
            final boolean scriptAnswered = request.getAttribute(ScriptResponseOverride.REQUEST_ATTRIBUTE)
                    instanceof ScriptResponseOverride decided && (null != decided.getStatus() || decided.isRaw());
            accessRecordEntity.setDuration(System.currentTimeMillis() - accessRecordEntity.getDuration());
            // Mask sensitive values before persisting to audit (execution path unaffected)
            accessRecordEntity.setParameters(ParamMaskUtils.mask(RequestParamLogger.getAndClear()));
            accessRecordEntity.setClientKey(fit(accessRecordEntity.getClientKey(), COLUMN_CLIENT_KEY));
            accessRecordEntity.setException(fit(accessRecordEntity.getException(), COLUMN_EXCEPTION));
            alarmExecutor.submit(() -> doRecord(apiConfigEntity, accessRecordEntity, httpStatus, accessTime, scriptAnswered));
        }
    }

    /**
     * Client expiry is judged here for every algorithm. A built-in token already dies with its client, but an
     * extension only proves who the caller is: left alone, a client past its {@code expire_at} would keep its
     * access, and a one-shot client — single-use because its one token is consumed by the first request — would
     * never be limited at all.
     */
    private void verifyClientUsable(ClientAccount account, ClientAuthenticator authenticator, String path) {
        long now = System.currentTimeMillis() / 1000;
        if (ClientAccount.isExpired(account.getExpireDuration(), account.getExpireAt(), now)) {
            log.warn("Expired client [{}] denied on path [{}], algorithm [{}]",
                    account.getAppKey(), path, authenticator.type());
            throw new UnAuthorizedException(I18nUtils.getMessage("client.id.expired"));
        }
        if (DurationTimeEnum.ONLY_ONCE == account.getExpireDuration()
                && !ClientAuthenticator.DEFAULT_TYPE.equals(ClientAuthenticator.normalizeType(authenticator.type()))) {
            log.warn("One-shot client [{}] denied on path [{}]: algorithm [{}] has no one-time token",
                    account.getAppKey(), path, authenticator.type());
            throw new UnAuthorizedException("Invalid credentials.");
        }
    }

    private String authenticate(ClientAuthenticator authenticator, ClientAuthenticationContext context) {
        try {
            String appKey = authenticator.authenticate(context);
            if (StringUtils.isBlank(appKey)) {
                throw new UnAuthorizedException("Invalid credentials.");
            }
            return appKey;
        } catch (UnAuthorizedException | CommonException e) {
            throw e;
        } catch (Throwable t) {
            log.error("Client authenticator [{}] failed on path [{}]: {}",
                    authenticator.type(), context.apiPath(), t.getMessage(), t);
            throw new UnAuthorizedException("Authentication failed.");
        }
    }

    private void doRecord(ApiAssignmentEntity config, AccessRecordEntity record, int status, long timestamp,
                          boolean scriptAnswered) {
        try {
            accessRecordMapper.insert(record);
        } catch (Exception e) {
            // The audit write runs on its own thread, so nothing would ever surface: say it out loud
            log.error("Failed to persist access record for api [{}], status [{}]: {}", config.getId(), status,
                    e.getMessage(), e);
        }
        if (status == HttpServletResponse.SC_OK) {
            return;
        }
        if (scriptAnswered) {
            // the script chose this status (a redirect, a 4xx it answers on purpose): the request did not fail
            return;
        }
        if (!Boolean.TRUE.equals(config.getAlarm())) {
            return;
        }

        // This runs on its own thread: an exception here would vanish into the Future without a
        // trace, so the alarm failure is logged where the failed request can be correlated with it
        try {
            Map<String, String> dataModel = AlarmModelUtils.getBusinessModel(config, record, timestamp);
            unifyAlarmOpsService.triggerAlarm(dataModel);
        } catch (Exception e) {
            log.error("Failed to trigger failure alarm for api [{}], status [{}]: {}", config.getId(), status,
                    e.getMessage(), e);
        }
    }

    /**
     * DATAPOLY_ACCESS_RECORD column widths, taking the narrower of the MySQL and PostgreSQL migrations.
     */
    private static final int COLUMN_PATH = 255;
    private static final int COLUMN_IP = 64;
    private static final int COLUMN_USER_AGENT = 255;
    private static final int COLUMN_CLIENT_KEY = 64;
    private static final int COLUMN_ADDR = 128;
    private static final int COLUMN_EXCEPTION = 1024;

    /**
     * Fits a value into its column. Several of them carry request headers as the caller sent them, and a
     * longer value fails the INSERT on both databases — which silently cost the access record and, behind
     * it, the failure alarm.
     */
    private static String fit(String value, int max) {
        return null == value || value.length() <= max ? value : value.substring(0, max);
    }

    @Override
    public void destroy() {
        // stop accepting audit writes; in-flight tasks finish, queued ones are dropped
        alarmExecutor.shutdown();
    }
}
