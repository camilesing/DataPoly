// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import com.cs.core.executor.AlarmHttpRequestFactory;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.RemovalListener;
import com.google.common.util.concurrent.UncheckedExecutionException;
import lombok.NoArgsConstructor;
import org.springframework.http.*;
import org.springframework.util.*;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

/**
 * Not a Spring bean on purpose: the builder state below is per script execution.
 * A shared singleton would let concurrently running scripts corrupt each other's
 * url/params/headers; {@code ScriptExecutorService} news one instance per run.
 */
@NoArgsConstructor
@Module(HttpModule.VAR_NAME)
public class HttpModule implements VarModuleInterface {

    protected static final String VAR_NAME = "http";

    /** The client every request uses that did not name its own timeouts: the factory's defaults (2 s / 60 s). */
    protected static final RestTemplate template = new RestTemplate(new AlarmHttpRequestFactory());

    /**
     * A RestTemplate per timeout pair a script named with {@link #timeout}, bounded: each one owns a pooled client,
     * so a script computing its timeouts from request data must not grow this without bound. Scripts name a handful
     * of pairs at most, so the bound is practically never reached; an evicted template's client is closed.
     */
    private static final Cache<String, RestTemplate> TIMED_TEMPLATES = CacheBuilder.newBuilder()
            .maximumSize(16)
            .removalListener((RemovalListener<String, RestTemplate>) removal -> {
                if (removal.wasEvicted() && removal.getValue() != null
                        && removal.getValue().getRequestFactory() instanceof AlarmHttpRequestFactory factory) {
                    factory.close();
                }
            })
            .build();

    private HttpHeaders httpHeaders = new HttpHeaders();
    private Class<?> responseType = Object.class;
    private MultiValueMap<String, Object> params = new LinkedMultiValueMap<>();
    private MultiValueMap<String, Object> data = new LinkedMultiValueMap<>();
    private Map<String, ?> variables = new HashMap<>();
    private String url;
    private HttpMethod method = HttpMethod.GET;
    private Object requestBody;
    /** Null until {@link #timeout}: the request then goes through the shared default client. */
    private Integer connectTimeoutMs;
    private Integer readTimeoutMs;

    /** The client of this request: the default one, or the one of the timeout pair this request named. */
    RestTemplate template() {
        if (null == connectTimeoutMs) {
            return template;
        }
        String pair = connectTimeoutMs + "/" + readTimeoutMs;
        try {
            return TIMED_TEMPLATES.get(pair,
                    () -> new RestTemplate(AlarmHttpRequestFactory.withTimeouts(connectTimeoutMs, readTimeoutMs)));
        } catch (ExecutionException | UncheckedExecutionException e) {
            Throwable cause = null == e.getCause() ? e : e.getCause();
            throw new IllegalStateException("http client for timeouts " + pair + " could not be built", cause);
        }
    }

    public HttpModule(String url) {
        this.url = url;
    }

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    @Comment("comment.http.connect")
    public HttpModule connect(@Comment("comment.param.targetUrl") String url) {
        return new HttpModule(url);
    }

    @Comment("comment.http.param")
    public HttpModule param(@Comment("comment.param.paramName") String key, @Comment("comment.param.paramValue") Object... values) {
        if (values != null) {
            for (Object value : values) {
                this.params.add(key, value);
            }
        }
        return this;
    }

    @Comment("comment.http.paramBatch")
    public HttpModule param(@Comment("comment.param.paramValue") Map<String, Object> values) {
        values.forEach((key, value) -> param(key, Objects.toString(value, "")));
        return this;
    }

    @Comment("comment.http.data")
    public HttpModule data(@Comment("comment.param.paramName") String key, @Comment("comment.param.paramValue") Object... values) {
        if (values != null) {
            for (Object value : values) {
                this.data.add(key, value);
            }
        }
        return this;
    }

    @Comment("comment.http.dataBatch")
    public HttpModule data(@Comment("comment.param.paramValue") Map<String, Object> values) {
        values.forEach((key, value) -> data(key, Objects.toString(value, "")));
        return this;
    }

    @Comment("comment.http.header")
    public HttpModule header(@Comment("comment.param.headerKey") String key, @Comment("comment.param.headerValue") String value) {
        httpHeaders.add(key, value);
        return this;
    }

    @Comment("comment.http.headerBatch")
    public HttpModule header(@Comment("comment.param.headerValue") Map<String, Object> values) {
        values.entrySet()
                .stream()
                .filter(it -> it.getValue() != null)
                .forEach(entry -> header(entry.getKey(), entry.getValue().toString()));
        return this;
    }

    @Comment("comment.http.method")
    public HttpModule method(@Comment("comment.param.httpMethod") HttpMethod method) {
        this.method = method;
        return this;
    }

    @Comment("comment.http.body")
    public HttpModule body(@Comment("comment.param.bodyValue") Object requestBody) {
        this.requestBody = requestBody;
        this.contentType(MediaType.APPLICATION_JSON);
        return this;
    }

    @Comment("comment.http.contentType")
    public HttpModule contentType(@Comment("comment.param.contentType") String contentType) {
        return contentType(MediaType.parseMediaType(contentType));
    }

    @Comment("comment.http.contentType")
    public HttpModule contentType(@Comment("comment.param.contentType") MediaType mediaType) {
        this.httpHeaders.setContentType(mediaType);
        return this;
    }

    @Comment("comment.http.expectBytes")
    public HttpModule expectBytes() {
        this.responseType = byte[].class;
        return this;
    }

    @Comment("comment.http.expectString")
    public HttpModule expectString() {
        this.responseType = String.class;
        return this;
    }

    /**
     * The timeouts of this request in milliseconds — time to connect and time to wait for the answer — on the
     * client the request goes through (the one the alarm factory builds, with these two values). A negative value
     * is an argument error; 0 is the client's "no limit". Builder state like the rest: it belongs to this request
     * and {@link #connect} hands out a fresh module without it.
     */
    @Comment("comment.http.timeout")
    public HttpModule timeout(@Comment("comment.param.connectTimeoutMs") int connectMs,
                              @Comment("comment.param.readTimeoutMs") int readMs) {
        if (connectMs < 0 || readMs < 0) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "http.timeout: connect and read timeouts must be 0 or more milliseconds, not ["
                            + connectMs + ", " + readMs + "]");
        }
        this.connectTimeoutMs = connectMs;
        this.readTimeoutMs = readMs;
        return this;
    }

    /**
     * HTTP Basic authentication: the {@code Authorization: Basic …} header for the user and password, replacing
     * an {@code Authorization} header set before it. The pair is encoded the way Spring's default does it, as
     * ISO-8859-1 (RFC 7617's legacy charset; ASCII credentials are the same in any charset). A user name with a
     * colon cannot be sent this way and is an argument error.
     */
    @Comment("comment.http.basicAuth")
    public HttpModule basicAuth(@Comment("comment.param.username") String username,
                                @Comment("comment.param.password") String password) {
        if (null == username || null == password) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "http.basicAuth: a username and a password are both required");
        }
        try {
            this.httpHeaders.setBasicAuth(username, password);
        } catch (IllegalArgumentException e) {
            // Spring refuses a user name with a colon (RFC 7617 splits the pair at the first one)
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "http.basicAuth: " + e.getMessage());
        }
        return this;
    }

    @Comment("comment.http.get")
    public ResponseEntity<?> get() {
        this.method(HttpMethod.GET);
        return this.execute();
    }

    @Comment("comment.http.post")
    public ResponseEntity<?> post() {
        this.method(HttpMethod.POST);
        return this.execute();
    }

    @Comment("comment.http.put")
    public ResponseEntity<?> put() {
        this.method(HttpMethod.PUT);
        return this.execute();
    }

    @Comment("comment.http.delete")
    public ResponseEntity<?> delete() {
        this.method(HttpMethod.DELETE);
        return this.execute();
    }

    @Comment("comment.http.execute")
    public ResponseEntity<?> execute() {
        // Local target: keep the configured url pristine so repeated execute() calls
        // do not stack the query string onto itself. The url's own template variables are expanded
        // first (as before); the parameters are then appended percent-encoded, so a value holding
        // '&', '=', a space or braces neither injects extra parameters nor trips the URI template
        // expansion.
        RestTemplate rest = template();
        URI target = rest.getUriTemplateHandler().expand(this.url, variables);
        if (!this.params.isEmpty()) {
            String queryString = this.params.entrySet().stream()
                    .flatMap(entry -> entry.getValue().stream()
                            .map(value -> encodeQueryParam(String.valueOf(entry.getKey())) + "="
                                    + encodeQueryParam(String.valueOf(value))))
                    .collect(Collectors.joining("&"));
            target = appendQuery(target, queryString);
        }
        HttpEntity<Object> requestEntity;
        if (!this.data.isEmpty()) {
            requestEntity = new HttpEntity<>(this.data, this.httpHeaders);
        } else if (this.requestBody != null) {
            requestEntity = new HttpEntity<>(this.requestBody, this.httpHeaders);
        } else {
            requestEntity = new HttpEntity<>(null, this.httpHeaders);
        }
        // a URI argument skips the second template expansion over the encoded parameters
        return rest.exchange(target, this.method, requestEntity, responseType);
    }

    /**
     * Appends an already encoded query string to an expanded URI. Deliberately done on the URI
     * text and not through {@code UriComponentsBuilder.fromUri}: the builder takes the host from
     * {@code URI.getHost()}, which is null for names such as {@code my_service}, and would
     * silently drop the authority of a url that worked before.
     */
    static URI appendQuery(URI uri, String queryString) {
        String text = uri.toASCIIString();
        int fragment = text.indexOf('#');
        String base = fragment < 0 ? text : text.substring(0, fragment);
        String tail = fragment < 0 ? "" : text.substring(fragment);
        return URI.create(base + (null == uri.getRawQuery() ? "?" : "&") + queryString + tail);
    }

    private static String encodeQueryParam(String value) {
        // Spring leaves '+' alone as a reserved sub-delim, but servers decode it as a space in a
        // query string: spell it out so the value arrives verbatim
        return UriUtils.encodeQueryParam(value, StandardCharsets.UTF_8).replace("+", "%2B");
    }
}