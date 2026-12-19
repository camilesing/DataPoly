/*
 * Copyright 2024-2025 the original author or authors.
 */

package io.modelcontextprotocol.spec;

import com.fasterxml.jackson.core.type.TypeReference;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import lombok.*;
import org.slf4j.*;
import reactor.core.publisher.*;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.*;

/**
 * Represents a Model Control Protocol (MCP) session on the server side. It manages
 * bidirectional JSON-RPC communication with the client.
 */
public class McpServerSession implements McpSession {

    private static final Logger logger = LoggerFactory.getLogger(McpServerSession.class);

    private final ConcurrentHashMap<Object, MonoSink<McpSchema.JSONRPCResponse>> pendingResponses = new ConcurrentHashMap<>();

    private final String id;

    private final AtomicLong requestCounter = new AtomicLong(0);

    private final InitRequestHandler initRequestHandler;

    private final InitNotificationHandler initNotificationHandler;

    private final Map<String, RequestHandler<?>> requestHandlers;

    private final Map<String, NotificationHandler> notificationHandlers;

    private final McpServerTransport transport;

    private final Sinks.One<McpAsyncServerExchange> exchangeSink = Sinks.one();

    private final AtomicReference<McpSchema.ClientCapabilities> clientCapabilities = new AtomicReference<>();

    private final AtomicReference<McpSchema.Implementation> clientInfo = new AtomicReference<>();

    private static final int STATE_UNINITIALIZED = 0;

    private static final int STATE_INITIALIZING = 1;

    private static final int STATE_INITIALIZED = 2;

    private final AtomicInteger state = new AtomicInteger(STATE_UNINITIALIZED);

    /**
     * Creates a new server session with the given parameters and the transport to use.
     *
     * @param id                      session id
     * @param transport               the transport to use
     * @param initHandler             called when a
     *                                {@link io.modelcontextprotocol.spec.McpSchema.InitializeRequest} is received by the
     *                                server
     * @param initNotificationHandler called when a
     *                                {@link McpSchema.METHOD_NOTIFICATION_INITIALIZED} is received.
     * @param requestHandlers         map of request handlers to use
     * @param notificationHandlers    map of notification handlers to use
     */
    public McpServerSession(String id, McpServerTransport transport, InitRequestHandler initHandler,
                            InitNotificationHandler initNotificationHandler, Map<String, RequestHandler<?>> requestHandlers,
                            Map<String, NotificationHandler> notificationHandlers) {
        this.id = id;
        this.transport = transport;
        this.initRequestHandler = initHandler;
        this.initNotificationHandler = initNotificationHandler;
        this.requestHandlers = requestHandlers;
        this.notificationHandlers = notificationHandlers;
    }

    public McpServerTransport getTransport() {
        return transport;
    }

    /**
     * Retrieve the session id.
     *
     * @return session id
     */
    public String getId() {
        return this.id;
    }

    /**
     * Called upon successful initialization sequence between the client and the server
     * with the client capabilities and information.
     * <p>
     * <a href=
     * "https://github.com/modelcontextprotocol/specification/blob/main/docs/specification/basic/lifecycle.md#initialization">Initialization
     * Spec</a>
     *
     * @param clientCapabilities the capabilities the connected client provides
     * @param clientInfo         the information about the connected client
     */
    public void init(McpSchema.ClientCapabilities clientCapabilities, McpSchema.Implementation clientInfo) {
        this.clientCapabilities.lazySet(clientCapabilities);
        this.clientInfo.lazySet(clientInfo);
    }

    private String generateRequestId() {
        return this.id + "-" + this.requestCounter.getAndIncrement();
    }

    @Override
    public <T> Mono<T> sendRequest(String method, Object requestParams, TypeReference<T> typeRef) {
        String requestId = this.generateRequestId();

        return Mono.<McpSchema.JSONRPCResponse>create(sink -> {
            this.pendingResponses.put(requestId, sink);
            McpSchema.JSONRPCRequest jsonrpcRequest = new McpSchema.JSONRPCRequest(McpSchema.JSONRPC_VERSION, method,
                    requestId, requestParams);
            this.transport.sendMessage(jsonrpcRequest).subscribe(v -> {
            }, error -> {
                this.pendingResponses.remove(requestId);
                sink.error(error);
            });
        }).timeout(Duration.ofSeconds(10))
                // remove the pending entry on ANY terminal signal (timeout, downstream
                // cancel included) — previously only send errors and received responses
                // removed it, so every timed-out request permanently leaked one entry
                .doFinally(signal -> this.pendingResponses.remove(requestId))
                .handle((jsonRpcResponse, sink) -> {
            if (jsonRpcResponse.getError() != null) {
                sink.error(new McpError(jsonRpcResponse.getError()));
            } else {
                if (typeRef.getType().equals(Void.class)) {
                    sink.complete();
                } else {
                    sink.next(this.transport.unmarshalFrom(jsonRpcResponse.getResult(), typeRef));
                }
            }
        });
    }

    @Override
    public Mono<Void> sendNotification(String method, Map<String, Object> params) {
        McpSchema.JSONRPCNotification jsonrpcNotification = new McpSchema.JSONRPCNotification(McpSchema.JSONRPC_VERSION,
                method, params);
        return this.transport.sendMessage(jsonrpcNotification);
    }

    /**
     * Called by the {@link McpServerTransportProvider} once the session is determined.
     * The purpose of this method is to dispatch the message to an appropriate handler as
     * specified by the MCP server implementation
     * ({@link io.modelcontextprotocol.server.McpAsyncServer} or
     * {@link io.modelcontextprotocol.server.McpSyncServer}) via
     * {@link McpServerSession.Factory} that the server creates.
     *
     * @param message the incoming JSON-RPC message
     * @return a Mono that completes when the message is processed
     */
    public Mono<Void> handle(McpSchema.JSONRPCMessage message) {
        return Mono.defer(() -> {
            // TODO handle errors for communication to without initialization happening
            // first
            if (message instanceof McpSchema.JSONRPCResponse) {
                McpSchema.JSONRPCResponse response = (McpSchema.JSONRPCResponse) message;
                logger.debug("Received Response: {}", response);
                MonoSink<McpSchema.JSONRPCResponse> sink = pendingResponses.remove(response.getId());
                if (sink == null) {
                    logger.warn("Unexpected response for unknown id {}", response.getId());
                } else {
                    sink.success(response);
                }
                return Mono.empty();
            } else if (message instanceof McpSchema.JSONRPCRequest) {
                McpSchema.JSONRPCRequest request = (McpSchema.JSONRPCRequest) message;
                logger.debug("Received request: {}", request);
                return handleIncomingRequest(request).onErrorResume(error -> {
                    McpSchema.JSONRPCResponse errorResponse = errorResponse(request.getId(), error);
                    // TODO: Should the error go to SSE or back as POST return?
                    return this.transport.sendMessage(errorResponse).then(Mono.empty());
                }).flatMap(this.transport::sendMessage);
            } else if (message instanceof McpSchema.JSONRPCNotification) {
                McpSchema.JSONRPCNotification notification = (McpSchema.JSONRPCNotification) message;
                // TODO handle errors for communication to without initialization
                // happening first
                logger.debug("Received notification: {}", notification);
                // TODO: in case of error, should the POST request be signalled?
                return handleIncomingNotification(notification)
                        .doOnError(error -> logger.error("Error handling notification: {}", error.getMessage()));
            } else {
                logger.warn("Received unknown message type: {}", message);
                return Mono.empty();
            }
        });
    }

    /**
     * Handles an incoming JSON-RPC request by routing it to the appropriate handler.
     *
     * @param request The incoming JSON-RPC request
     * @return A Mono containing the JSON-RPC response
     */
    private Mono<McpSchema.JSONRPCResponse> handleIncomingRequest(McpSchema.JSONRPCRequest request) {
        return Mono.defer(() -> {
            Mono<?> resultMono;
            if (McpSchema.METHOD_INITIALIZE.equals(request.getMethod())) {
                // TODO handle situation where already initialized!
                McpSchema.InitializeRequest initializeRequest = transport.unmarshalFrom(request.getParams(),
                        new TypeReference<McpSchema.InitializeRequest>() {
                        });

                this.state.lazySet(STATE_INITIALIZING);
                this.init(initializeRequest.getCapabilities(), initializeRequest.getClientInfo());
                resultMono = this.initRequestHandler.handle(initializeRequest);
            } else {
                // TODO handle errors for communication to this session without
                // initialization happening first
                RequestHandler handler = this.requestHandlers.get(request.getMethod());
                if (handler == null) {
                    MethodNotFoundError error = getMethodNotFoundError(request.getMethod());
                    return Mono.just(new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION, request.getId(), null,
                            new McpSchema.JSONRPCResponse.JSONRPCError(McpSchema.ErrorCodes.METHOD_NOT_FOUND,
                                    error.getMessage(), error.getData())));
                }
                // Local change (datapoly security review): the state was written and never read. Before
                // notifications/initialized the exchange does not exist, so this used to wait on a sink that
                // never emitted: the request never completed, and the transport thread blocked on it for its
                // whole wait (60 s on the WebMvc transports) before answering 500. The spec's answer is -32002.
                if (STATE_INITIALIZED != this.state.get()) {
                    logger.warn("Refusing {} before the session is initialized", request.getMethod());
                    return Mono.just(new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION, request.getId(), null,
                            new McpSchema.JSONRPCResponse.JSONRPCError(SERVER_NOT_INITIALIZED,
                                    "Server not initialized", null)));
                }

                resultMono = this.exchangeSink.asMono().flatMap(exchange -> handler.handle(exchange, request.getParams()));
            }
            return resultMono
                    .map(result -> new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION, request.getId(), result, null))
                    .onErrorResume(error -> Mono.just(errorResponse(request.getId(), error)));
        });
    }

    /** The JSON-RPC "Server not initialized" code of the spec; {@link McpSchema.ErrorCodes} has no constant for it. */
    private static final int SERVER_NOT_INITIALIZED = -32002;

    /**
     * The error answer for a failed request. Local change (datapoly security review): the exception's own
     * message used to be echoed to the client — a missing or malformed {@code params} came back as
     * "Cannot invoke CallToolRequest.getName() because callToolRequest is null", a serializer or driver
     * text likewise. Only a deliberate {@link McpError} keeps its message; bad parameters answer
     * "Invalid params", everything else "Internal error", and the detail stays in the log.
     */
    private static McpSchema.JSONRPCResponse errorResponse(Object id, Throwable error) {
        int code;
        String message;
        if (error instanceof McpError) {
            code = McpSchema.ErrorCodes.INVALID_PARAMS;
            message = error.getMessage();
        } else if (error instanceof IllegalArgumentException || error instanceof NullPointerException
                || error instanceof ClassCastException) {
            code = McpSchema.ErrorCodes.INVALID_PARAMS;
            message = "Invalid params";
        } else {
            code = McpSchema.ErrorCodes.INTERNAL_ERROR;
            message = "Internal error";
        }
        logger.warn("A request is answered with {} ({}): {}", message, code, error.toString());
        return new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION, id, null,
                new McpSchema.JSONRPCResponse.JSONRPCError(code, message, null));
    }

    /**
     * Handles an incoming JSON-RPC notification by routing it to the appropriate handler.
     *
     * @param notification The incoming JSON-RPC notification
     * @return A Mono that completes when the notification is processed
     */
    private Mono<Void> handleIncomingNotification(McpSchema.JSONRPCNotification notification) {
        return Mono.defer(() -> {
            if (McpSchema.METHOD_NOTIFICATION_INITIALIZED.equals(notification.getMethod())) {
                this.state.lazySet(STATE_INITIALIZED);
                exchangeSink.tryEmitValue(new McpAsyncServerExchange(this, clientCapabilities.get(), clientInfo.get()));
                return this.initNotificationHandler.handle();
            }

            NotificationHandler handler = notificationHandlers.get(notification.getMethod());
            if (handler == null) {
                logger.error("No handler registered for notification method: {}", notification.getMethod());
                return Mono.empty();
            }
            // no exchange before notifications/initialized (see handleIncomingRequest): dropped, not waited on
            if (STATE_INITIALIZED != this.state.get()) {
                logger.warn("Dropping {} before the session is initialized", notification.getMethod());
                return Mono.empty();
            }
            return this.exchangeSink.asMono().flatMap(exchange -> handler.handle(exchange, notification.getParams()));
        });
    }

    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class MethodNotFoundError {
        String method;
        String message;
        Object data;
    }

    static MethodNotFoundError getMethodNotFoundError(String method) {
        switch (method) {
            case McpSchema.METHOD_ROOTS_LIST:
                return new MethodNotFoundError(method, "Roots not supported",
                        Collections.singletonMap("reason", "Client does not have roots capability"));
            default:
                return new MethodNotFoundError(method, "Method not found: " + method, null);
        }
    }

    @Override
    public Mono<Void> closeGracefully() {
        return Mono.defer(() -> {
            // fail waiters so callers do not sit on their timeouts after the session is gone
            this.failPendingResponses("Server session closed");
            return this.transport.closeGracefully();
        });
    }

    @Override
    public void close() {
        this.failPendingResponses("Server session closed");
        this.transport.close();
    }

    private void failPendingResponses(String reason) {
        for (Map.Entry<Object, MonoSink<McpSchema.JSONRPCResponse>> entry : this.pendingResponses.entrySet()) {
            if (this.pendingResponses.remove(entry.getKey(), entry.getValue())) {
                entry.getValue().error(new McpError(reason));
            }
        }
    }

    /**
     * Request handler for the initialization request.
     */
    public interface InitRequestHandler {

        /**
         * Handles the initialization request.
         *
         * @param initializeRequest the initialization request by the client
         * @return a Mono that will emit the result of the initialization
         */
        Mono<McpSchema.InitializeResult> handle(McpSchema.InitializeRequest initializeRequest);

    }

    /**
     * Notification handler for the initialization notification from the client.
     */
    public interface InitNotificationHandler {

        /**
         * Specifies an action to take upon successful initialization.
         *
         * @return a Mono that will complete when the initialization is acted upon.
         */
        Mono<Void> handle();

    }

    /**
     * A handler for client-initiated notifications.
     */
    public interface NotificationHandler {

        /**
         * Handles a notification from the client.
         *
         * @param exchange the exchange associated with the client that allows calling
         *                 back to the connected client or inspecting its capabilities.
         * @param params   the parameters of the notification.
         * @return a Mono that completes once the notification is handled.
         */
        Mono<Void> handle(McpAsyncServerExchange exchange, Object params);

    }

    /**
     * A handler for client-initiated requests.
     *
     * @param <T> the type of the response that is expected as a result of handling the
     *            request.
     */
    public interface RequestHandler<T> {

        /**
         * Handles a request from the client.
         *
         * @param exchange the exchange associated with the client that allows calling
         *                 back to the connected client or inspecting its capabilities.
         * @param params   the parameters of the request.
         * @return a Mono that will emit the response to the request.
         */
        Mono<T> handle(McpAsyncServerExchange exchange, Object params);

    }

    /**
     * Factory for creating server sessions which delegate to a provided 1:1 transport
     * with a connected client.
     */
    @FunctionalInterface
    public interface Factory {

        /**
         * Creates a new 1:1 representation of the client-server interaction.
         *
         * @param sessionTransport the transport to use for communication with the client.
         * @return a new server session.
         */
        McpServerSession create(McpServerTransport sessionTransport);

    }

}
