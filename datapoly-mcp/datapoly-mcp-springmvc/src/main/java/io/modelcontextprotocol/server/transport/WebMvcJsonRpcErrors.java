// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
// Copyright 2025-2026 the DataPoly authors (local addition to the vendored MCP SDK)
package io.modelcontextprotocol.server.transport;

import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.EntityResponse;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * The error answer of the two WebMvc transports: a JSON-RPC error object with a fixed message.
 *
 * <p>Local change (datapoly security review): the transports used to answer with a bare
 * {@code McpError} as the body. Serialized by the MVC message converter as a Throwable bean, that body
 * carried {@code stackTrace}, {@code cause}, {@code suppressed} and class names to whoever called — an
 * unauthenticated caller included — and the 500 branch echoed the exception's own message (driver,
 * serializer and Reactor texts). The detail now goes to the log only; the caller gets the code and a
 * fixed sentence.</p>
 */
final class WebMvcJsonRpcErrors {

    /** JSON-RPC "Server not initialized": the spec's code, absent from {@link McpSchema.ErrorCodes}. */
    static final int SERVER_NOT_INITIALIZED = -32002;

    private WebMvcJsonRpcErrors() {
    }

    static ServerResponse of(HttpStatus status, int code, String message) {
        McpSchema.JSONRPCResponse body = new McpSchema.JSONRPCResponse();
        body.setJsonrpc(McpSchema.JSONRPC_VERSION);
        body.setId(null);
        body.setResult(null);
        body.setError(new McpSchema.JSONRPCResponse.JSONRPCError(code, message, null));
        return ServerResponse.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    /** The JSON-RPC error a {@link ServerResponse} built by {@link #of} carries. */
    static McpSchema.JSONRPCResponse.JSONRPCError errorOf(ServerResponse response) {
        if (!(response instanceof EntityResponse<?> entity)) {
            throw new AssertionError("expected a body on the " + response.statusCode() + " answer");
        }
        Object body = entity.entity();
        if (!(body instanceof McpSchema.JSONRPCResponse jsonRpc)) {
            throw new AssertionError("expected a JSON-RPC error body, got " + (null == body ? null : body.getClass()));
        }
        return jsonRpc.getError();
    }
}
