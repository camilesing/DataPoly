/*
 * Copyright 2024-2024 the original author or authors.
 */

package io.modelcontextprotocol.server.transport;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.*;
import io.modelcontextprotocol.util.Assert;
import org.slf4j.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.function.*;
import org.springframework.web.servlet.function.ServerResponse.SseBuilder;
import reactor.core.publisher.*;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Server-side implementation of the Model Context Protocol (MCP) transport layer using
 * HTTP with Server-Sent Events (SSE) through Spring WebMVC. This implementation provides
 * a bridge between synchronous WebMVC operations and reactive programming patterns to
 * maintain compatibility with the reactive transport interface.
 *
 * <p>
 * Key features:
 * <ul>
 * <li>Implements bidirectional communication using HTTP POST for client-to-server
 * messages and SSE for server-to-client messages</li>
 * <li>Manages client sessions with unique IDs for reliable message delivery</li>
 * <li>Supports graceful shutdown with proper session cleanup</li>
 * <li>Provides JSON-RPC message handling through configured endpoints</li>
 * <li>Includes built-in error handling and logging</li>
 * </ul>
 *
 * <p>
 * The transport operates on two main endpoints:
 * <ul>
 * <li>{@code /sse} - The SSE endpoint where clients establish their event stream
 * connection</li>
 * <li>A configurable message endpoint where clients send their JSON-RPC messages via HTTP
 * POST</li>
 * </ul>
 *
 * <p>
 * This implementation uses {@link ConcurrentHashMap} to safely manage multiple client
 * sessions in a thread-safe manner. Each client session is assigned a unique ID and
 * maintains its own SSE connection.
 *
 * @author Christian Tzolov
 * @author Alexandros Pappas
 * @see McpServerTransportProvider
 * @see RouterFunction
 */
public class WebMvcSseServerTransportProvider implements McpServerTransportProvider {

    private static final Logger logger = LoggerFactory.getLogger(WebMvcSseServerTransportProvider.class);

    /**
     * Event type for JSON-RPC messages sent through the SSE connection.
     */
    public static final String MESSAGE_EVENT_TYPE = "message";

    /**
     * Event type for sending the message endpoint URI to clients.
     */
    public static final String ENDPOINT_EVENT_TYPE = "endpoint";

    /**
     * Default SSE endpoint path as specified by the MCP transport specification.
     */
    public static final String DEFAULT_SSE_ENDPOINT = "/sse";

    private final ObjectMapper objectMapper;

    private final WebMvcSseServerAuthChecker serverAuthChecker;

    private final String messageEndpoint;

    private final String sseEndpoint;

    private final RouterFunction<ServerResponse> routerFunction;

    private McpServerSession.Factory sessionFactory;

    /**
     * Map of active client sessions, keyed by session ID.
     */
    private final ConcurrentHashMap<String, McpServerSession> sessions = new ConcurrentHashMap<>();

    // Local change (datapoly security review): the token that opened each session, keyed by the same
    // session ID. The message endpoint re-validates it on every message, because a token revoked after
    // the handshake (client row deleted, manage flag removed) used to keep its access for as long as the
    // SSE stream lived. Server memory only; never logged.
    private final ConcurrentHashMap<String, String> sessionTokens = new ConcurrentHashMap<>();

    /**
     * Flag indicating if the transport is shutting down.
     */
    private volatile boolean isClosing = false;

    /**
     * Upper bound for processing a single message while parked on an MVC request
     * thread; the previous unbounded block() let one hung handler pin the worker
     * thread forever.
     */
    private static final Duration MESSAGE_HANDLING_TIMEOUT = Duration.ofSeconds(60);

    /**
     * Constructs a new WebMvcSseServerTransportProvider instance.
     *
     * @param objectMapper    The ObjectMapper to use for JSON serialization/deserialization
     *                        of messages.
     * @param messageEndpoint The endpoint URI where clients should send their JSON-RPC
     *                        messages via HTTP POST. This endpoint will be communicated to clients through the
     *                        SSE connection's initial endpoint event.
     * @param sseEndpoint     The endpoint URI where clients establish their SSE connections.
     * @throws IllegalArgumentException if any parameter is null
     */
    public WebMvcSseServerTransportProvider(ObjectMapper objectMapper, WebMvcSseServerAuthChecker serverAuthChecker, String messageEndpoint, String sseEndpoint) {
        Assert.notNull(objectMapper, "ObjectMapper must not be null");
        Assert.notNull(messageEndpoint, "Message endpoint must not be null");
        Assert.notNull(sseEndpoint, "SSE endpoint must not be null");

        this.objectMapper = objectMapper;
        this.serverAuthChecker = serverAuthChecker;
        this.messageEndpoint = messageEndpoint;
        this.sseEndpoint = sseEndpoint;
        this.routerFunction = RouterFunctions.route()
                .GET(this.sseEndpoint, this::handleSseConnection)
                .POST(this.messageEndpoint, this::handleMessage)
                .build();
    }

    /**
     * Constructs a new WebMvcSseServerTransportProvider instance with the default SSE
     * endpoint.
     *
     * @param objectMapper    The ObjectMapper to use for JSON serialization/deserialization
     *                        of messages.
     * @param messageEndpoint The endpoint URI where clients should send their JSON-RPC
     *                        messages via HTTP POST. This endpoint will be communicated to clients through the
     *                        SSE connection's initial endpoint event.
     * @throws IllegalArgumentException if either objectMapper or messageEndpoint is null
     */
    public WebMvcSseServerTransportProvider(ObjectMapper objectMapper, WebMvcSseServerAuthChecker serverAuthChecker, String messageEndpoint) {
        this(objectMapper, serverAuthChecker, messageEndpoint, DEFAULT_SSE_ENDPOINT);
    }

    @Override
    public void setSessionFactory(McpServerSession.Factory sessionFactory) {
        this.sessionFactory = sessionFactory;
    }

    /**
     * Broadcasts a notification to all connected clients through their SSE connections.
     * The message is serialized to JSON and sent as an SSE event with type "message". If
     * any errors occur during sending to a particular client, they are logged but don't
     * prevent sending to other clients.
     *
     * @param method The method name for the notification
     * @param params The parameters for the notification
     * @return A Mono that completes when the broadcast attempt is finished
     */
    @Override
    public Mono<Void> notifyClients(String method, Map<String, Object> params) {
        if (sessions.isEmpty()) {
            logger.debug("No active sessions to broadcast message to");
            return Mono.empty();
        }

        logger.debug("Attempting to broadcast message to {} active sessions", sessions.size());

        return Flux.fromIterable(sessions.values())
                .flatMap(session -> session.sendNotification(method, params)
                        .doOnError(
                                e -> logger.error("Failed to send message to session {}: {}", session.getId(), e.getMessage()))
                        .onErrorStop()) // .onErrorComplete())
                .then();
    }

    /**
     * Initiates a graceful shutdown of the transport. This method:
     * <ul>
     * <li>Sets the closing flag to prevent new connections</li>
     * <li>Closes all active SSE connections</li>
     * <li>Removes all session records</li>
     * </ul>
     *
     * @return A Mono that completes when all cleanup operations are finished
     */
    @Override
    public Mono<Void> closeGracefully() {
        return Flux.fromIterable(sessions.values()).doFirst(() -> {
                    this.isClosing = true;
                    logger.debug("Initiating graceful shutdown with {} active sessions", sessions.size());
                })
                .flatMap(McpServerSession::closeGracefully)
                .then()
                .doOnSuccess(v -> logger.debug("Graceful shutdown completed"));
    }

    /**
     * Returns the RouterFunction that defines the HTTP endpoints for this transport. The
     * router function handles two endpoints:
     * <ul>
     * <li>GET /sse - For establishing SSE connections</li>
     * <li>POST [messageEndpoint] - For receiving JSON-RPC messages from clients</li>
     * </ul>
     *
     * @return The configured RouterFunction for handling HTTP requests
     */
    public RouterFunction<ServerResponse> getRouterFunction() {
        return this.routerFunction;
    }

    /**
     * Handles new SSE connection requests from clients by creating a new session and
     * establishing an SSE connection. This method:
     * <ul>
     * <li>Generates a unique session ID</li>
     * <li>Creates a new session with a WebMvcMcpSessionTransport</li>
     * <li>Sends an initial endpoint event to inform the client where to send
     * messages</li>
     * <li>Maintains the session in the sessions map</li>
     * </ul>
     *
     * @param request The incoming server request
     * @return A ServerResponse configured for SSE communication, or an error response if
     * the server is shutting down or the connection fails
     */
    // Local change (datapoly security review): package-private so datapoly-test can drive the connect
    // path without the Servlet machinery, like the handlers of WebMvcStreamHttpServerProvider.
    ServerResponse handleSseConnection(ServerRequest request) {
        if (this.isClosing) {
            return WebMvcJsonRpcErrors.of(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
        }

        // Local change (datapoly security review): an unauthenticated connect used to answer 400. It now
        // answers 401 with the same status and body the Streamable HTTP endpoint gives an unauthenticated
        // call (WebMvcStreamHttpServerProvider#checkToken), so both transports of a server enforce one rule.
        String accessToken = null != this.serverAuthChecker
                ? request.param(this.serverAuthChecker.getTokenParamName()).orElse(null)
                : null;
        if (null != this.serverAuthChecker) {
            if (null == accessToken) {
                return WebMvcJsonRpcErrors.of(HttpStatus.UNAUTHORIZED, McpSchema.ErrorCodes.INVALID_REQUEST, "MCP token missing");
            }
            if (!this.serverAuthChecker.checkTokenValid(accessToken)) {
                return WebMvcJsonRpcErrors.of(HttpStatus.UNAUTHORIZED, McpSchema.ErrorCodes.INVALID_REQUEST, "MCP token invalid");
            }
        }

        String sessionId = UUID.randomUUID().toString();
        logger.debug("Creating new SSE connection for session: {}", sessionId);

        // Send initial endpoint event
        try {
            // Local change (datapoly security review): the response is created by sseResponse(..), and the
            // callback binds the session to the token that opened it (token first: a message must never
            // find a session whose token is not recorded yet).
            return this.sseResponse(sseBuilder -> {
                sseBuilder.onComplete(() -> {
                    logger.debug("SSE connection completed for session: {}", sessionId);
                    removeSession(sessionId);
                });
                sseBuilder.onTimeout(() -> {
                    logger.debug("SSE connection timed out for session: {}", sessionId);
                    removeSession(sessionId);
                });
                sseBuilder.onError(ex -> {
                    // a broken/aborted connection does not always run onComplete/onTimeout
                    logger.debug("SSE connection errored for session: {}: {}", sessionId, ex.getMessage());
                    removeSession(sessionId);
                });

                WebMvcMcpSessionTransport sessionTransport = new WebMvcMcpSessionTransport(sessionId, sseBuilder);
                McpServerSession session = sessionFactory.create(sessionTransport);
                if (null != this.serverAuthChecker) {
                    this.sessionTokens.put(sessionId, accessToken);
                }
                this.sessions.put(sessionId, session);

                try {
                    sseBuilder.id(sessionId)
                            .event(ENDPOINT_EVENT_TYPE)
                            .data(messageEndpoint + "?sessionId=" + sessionId);
                } catch (Exception e) {
                    logger.error("Failed to send initial endpoint event: {}", e.getMessage());
                    sseBuilder.error(e);
                }
            });
        } catch (Exception e) {
            logger.error("Failed to send initial endpoint event to session {}: {}", sessionId, e.getMessage());
            sessions.remove(sessionId);
            return ServerResponse.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    // Local change (datapoly security review): the one place the SSE response is created. Package-private so
    // the test of this package can run the connect callback against a recording stream instead of the
    // Servlet-backed one, which needs a running container's async machinery.
    ServerResponse sseResponse(Consumer<SseBuilder> consumer) {
        return ServerResponse.sse(consumer, Duration.ZERO);
    }

    /**
     * Removes a session from the active map and closes it so its pending request
     * waiters are failed instead of waiting out their timeouts.
     */
    private void removeSession(String sessionId) {
        McpServerSession removed = this.sessions.remove(sessionId);
        // Local change (datapoly security review): the token of a closing session must not outlive it
        this.sessionTokens.remove(sessionId);
        if (removed != null) {
            try {
                removed.close();
            }
            catch (Exception e) {
                logger.warn("Failed to close session {} on SSE termination: {}", sessionId, e.getMessage());
            }
        }
    }

    /**
     * Handles incoming JSON-RPC messages from clients. This method:
     * <ul>
     * <li>Deserializes the request body into a JSON-RPC message</li>
     * <li>Processes the message through the session's handle method</li>
     * <li>Returns appropriate HTTP responses based on the processing result</li>
     * </ul>
     *
     * @param request The incoming server request containing the JSON-RPC message
     * @return A ServerResponse indicating success (200 OK) or appropriate error status
     * with error details in case of failures
     */
    // Local change (datapoly security review): package-private so datapoly-test can drive the message
    // path without the Servlet machinery, like the handlers of WebMvcStreamHttpServerProvider.
    ServerResponse handleMessage(ServerRequest request) {
        if (this.isClosing) {
            return WebMvcJsonRpcErrors.of(HttpStatus.SERVICE_UNAVAILABLE, McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
        }

        if (!request.param("sessionId").isPresent()) {
            return WebMvcJsonRpcErrors.of(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID missing in message endpoint");
        }

        String sessionId = request.param("sessionId").get();
        McpServerSession session = sessions.get(sessionId);

        if (session == null) {
            return WebMvcJsonRpcErrors.of(HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found: " + sessionId);
        }

        // Local change (datapoly security review): the session id alone used to be the credential here, so
        // a token revoked after the handshake kept working for as long as the SSE stream lived. Every
        // message now re-validates the token that opened the session through the same checker as the
        // connect (for the admin server that includes the manage flag). A token that is no longer valid
        // gets 401 in the Streamable HTTP endpoint's shape and the session is closed, so nothing more is
        // delivered on that stream. The lookup sits before the try/catch below on purpose: its own failure
        // must not be echoed to the caller as raw exception text.
        if (null != this.serverAuthChecker) {
            String accessToken = this.sessionTokens.get(sessionId);
            if (null == accessToken || !this.serverAuthChecker.checkTokenValid(accessToken)) {
                logger.warn("Refusing a message of SSE session {}: its token is no longer valid", sessionId);
                removeSession(sessionId);
                return WebMvcJsonRpcErrors.of(HttpStatus.UNAUTHORIZED, McpSchema.ErrorCodes.INVALID_REQUEST, "MCP token invalid");
            }
        }

        try {
            String body = request.body(String.class);
            McpSchema.JSONRPCMessage message = McpSchema.deserializeJsonRpcMessage(objectMapper, body);

            // Process the message through the session's handle method; bound the wait so a
            // hung handler cannot pin the MVC worker thread forever
            session.handle(message).block(MESSAGE_HANDLING_TIMEOUT); // Block for WebMVC compatibility

            return ServerResponse.ok().build();
        } catch (IllegalArgumentException | IOException e) {
            logger.error("Failed to deserialize message: {}", e.getMessage());
            return WebMvcJsonRpcErrors.of(HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST, "Invalid message format");
        } catch (Exception e) {
            logger.error("Error handling message", e);
            // the exception's text stays in the log; the caller gets the code and a fixed sentence
            return WebMvcJsonRpcErrors.of(HttpStatus.INTERNAL_SERVER_ERROR, McpSchema.ErrorCodes.INTERNAL_ERROR, "Internal error");
        }
    }

    /**
     * Implementation of McpServerTransport for WebMVC SSE sessions. This class handles
     * the transport-level communication for a specific client session.
     */
    private class WebMvcMcpSessionTransport implements McpServerTransport {

        private final String sessionId;

        private final SseBuilder sseBuilder;

        /**
         * Creates a new session transport with the specified ID and SSE builder.
         *
         * @param sessionId  The unique identifier for this session
         * @param sseBuilder The SSE builder for sending server events to the client
         */
        WebMvcMcpSessionTransport(String sessionId, SseBuilder sseBuilder) {
            this.sessionId = sessionId;
            this.sseBuilder = sseBuilder;
            logger.debug("Session transport {} initialized with SSE builder", sessionId);
        }

        /**
         * Sends a JSON-RPC message to the client through the SSE connection.
         *
         * @param message The JSON-RPC message to send
         * @return A Mono that completes when the message has been sent
         */
        @Override
        public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
            return Mono.fromRunnable(() -> {
                String jsonText;
                try {
                    jsonText = objectMapper.writeValueAsString(message);
                } catch (Exception e) {
                    throw new IllegalStateException("Failed to serialize a message for session " + sessionId, e);
                }
                // Local change (datapoly security review): two responses of the same session, or a response
                // and a list_changed broadcast, can be sent from two threads at once. The SSE builder keeps
                // one StringBuilder per connection and writes without a lock, so interleaving the id/event
                // and data calls of two frames corrupted both; the whole frame is built under one monitor.
                // A failed write is reported to the session instead of being swallowed as a normal completion.
                try {
                    synchronized (sseBuilder) {
                        sseBuilder.id(sessionId).event(MESSAGE_EVENT_TYPE).data(jsonText);
                    }
                } catch (Exception e) {
                    // reported to the session as a failure: a normal completion here told the session the
                    // response had been delivered when it had not been
                    throw new IllegalStateException("Failed to send a message to session " + sessionId, e);
                }
                logger.debug("Message sent to session {}", sessionId);
            });
        }

        /**
         * Converts data from one type to another using the configured ObjectMapper.
         *
         * @param data    The source data object to convert
         * @param typeRef The target type reference
         * @param <T>     The target type
         * @return The converted object of type T
         */
        @Override
        public <T> T unmarshalFrom(Object data, TypeReference<T> typeRef) {
            return objectMapper.convertValue(data, typeRef);
        }

        /**
         * Initiates a graceful shutdown of the transport.
         *
         * @return A Mono that completes when the shutdown is complete
         */
        @Override
        public Mono<Void> closeGracefully() {
            return Mono.fromRunnable(() -> {
                logger.debug("Closing session transport: {}", sessionId);
                try {
                    sseBuilder.complete();
                    logger.debug("Successfully completed SSE builder for session {}", sessionId);
                } catch (Exception e) {
                    logger.warn("Failed to complete SSE builder for session {}: {}", sessionId, e.getMessage());
                }
            });
        }

        /**
         * Closes the transport immediately.
         */
        @Override
        public void close() {
            try {
                sseBuilder.complete();
                logger.debug("Successfully completed SSE builder for session {}", sessionId);
            } catch (Exception e) {
                logger.warn("Failed to complete SSE builder for session {}: {}", sessionId, e.getMessage());
            }
        }

    }

}
