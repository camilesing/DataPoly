// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.consts;

public abstract class Constants {

    public static final String API_PATH_PREFIX = "api";

    public static final String MANAGER_API_PREFIX = "/datapoly/manager/api";
    public static final String MANAGER_API_V1 = MANAGER_API_PREFIX + "/v1";

    public static final String REQUEST_HEADER_GATEWAY_IP = "Request-Gateway-IP";

    /**
     * The address of the client a gateway saw, stamped by the gateway's {@code ClientAddressFilter} over
     * whatever the caller sent. Read by the lockout keys' address judge, and only when the peer is a
     * trusted proxy — never for an access-control decision.
     */
    public static final String REQUEST_HEADER_CLIENT_IP = "X-DATAPOLY-Client-IP";

    /**
     * The id that ties the log lines of one request together across gateway → executor/manager.
     * Settled by the gateway's {@code ClientAddressFilter} for every request: the caller's own value
     * when well formed, a minted one otherwise; carried as the single value on the routed request and
     * written back on the response. Correlation only: no decision reads it. The servlet services bind
     * it to the MDC ({@link #TRACE_ID_MDC_KEY}).
     */
    public static final String REQUEST_HEADER_TRACE_ID = "X-DATAPOLY-Trace-Id";

    /**
     * The MDC key the trace id is bound to on the servlet services' request thread; the logback
     * patterns print it as {@code [%X{traceId}]}.
     */
    public static final String TRACE_ID_MDC_KEY = "traceId";

    /** The API a running script belongs to ("<id>/<name>"), for the script's own log lines; correlation only. */
    public static final String SCRIPT_API_MDC_KEY = "scriptApi";

    public static final String PARAM_PAGE_NUMBER = "apiPageNum";
    public static final String PARAM_PAGE_SIZE = "apiPageSize";

    /** GRAPHQL engine fixed request parameters: the query document and its variables, both REQUEST_BODY */
    public static final String PARAM_GRAPHQL_QUERY = "query";
    public static final String PARAM_GRAPHQL_VARIABLES = "variables";

    public static final String GATEWAY_APPLICATION_NAME = "datapoly-gateway";

    public static final String MANAGER_APPLICATION_NAME = "datapoly-manager";

    public static final String CACHE_KEY_TOKEN_CLIENT = "token_client";

    public static final Long CLIENT_TOKEN_DURATION_SECONDS = 7200L;

    public static final Long CLIENT_TOKEN_LONGEVITY = -1L;

    public static final int SC_TOO_MANY_REQUESTS = 429;

    public static final String CACHE_NAME_API_RESPONSE = "response_result";

    public static final String CACHE_NAME_API_VAR = "variable_value";

    public static final String API_DOC_PATH_PREFIX = "/apidoc";

    public static final String SYS_PARAM_KEY_API_DOC_OPEN = "apiDocOpen";

    public static final String SYS_PARAM_KEY_SWAGGER_INFO_TITLE = "apiDocInfoTitle";

    public static final String SYS_PARAM_KEY_SWAGGER_INFO_VERSION = "apiDocInfoVersion";

    public static final String SYS_PARAM_KEY_SWAGGER_INFO_DESCRIPTION = "apiDocInfoDescription";

    public static final String SYS_PARAM_KEY_MCP_TOOL_LIST_PAGE_SIZE = "mcpToolListPageSize";

    public static final String SYS_PARAM_KEY_GATEWAY_URL = "gatewayUrl";

    public static final String SYS_PARAM_KEY_MANAGER_URL = "managerUrl";

    public static final String DEFAULT_MCP_TOKEN_PRAM_NAME = "token";
    public static final String DEFAULT_STREAM_ENDPOINT = "/mcp";
    public static final String DEFAULT_SSE_ENDPOINT = "/mcp/sse";
    public static final String MESSAGE_ENDPOINT = "/mcp/message";
    public static final String MCP_SERVER_NAME = "datapoly-mcp-server";

    public static final String ADMIN_STREAM_ENDPOINT = "/mcp/admin";
    public static final String ADMIN_SSE_ENDPOINT = "/mcp/admin/sse";
    public static final String ADMIN_MESSAGE_ENDPOINT = "/mcp/admin/message";
    public static final String MCP_ADMIN_SERVER_NAME = "datapoly-mcp-admin-server";

    public static final String getResourceName(String method, String path) {
        return String.format("/%s/%s[%s]", Constants.API_PATH_PREFIX, path, method);
    }
}
