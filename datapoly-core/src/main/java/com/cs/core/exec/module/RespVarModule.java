// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import cn.hutool.extra.spring.SpringUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The response as a script shapes it. Not a Spring bean: the executor news one instance per execution with
 * its {@link ScriptResponseOverride} (the http module's pattern — shared state would let concurrent scripts
 * corrupt each other's response). Every method records and returns; nothing is written until the engine
 * answered. The methods are named like the module ({@code resp.header}, {@code resp.status}, ...), and
 * {@code setHeader}/{@code setStatus} are refused by the servlet API's names on purpose.
 */
@Slf4j
@Module(RespVarModule.VAR_NAME)
public class RespVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "resp";

    /** Configuration key of the download size cap; {@link #DEFAULT_MAX_DOWNLOAD_BYTES} applies when it is not set. */
    public static final String MAX_DOWNLOAD_BYTES_KEY = "datapoly.script.resp.max-download-bytes";
    /** The bytes one {@code resp.download} may answer altogether; the content lives in memory until it is written. */
    public static final long DEFAULT_MAX_DOWNLOAD_BYTES = 10L * 1024 * 1024;
    private static volatile long maxDownloadBytes = DEFAULT_MAX_DOWNLOAD_BYTES;
    /** The configured cap is read once, on the first download of the JVM. */
    private static final AtomicBoolean LIMIT_LOADED = new AtomicBoolean(false);

    /** The download size cap in bytes; 0 or less means no limit. */
    static long maxDownloadBytes() {
        if (LIMIT_LOADED.compareAndSet(false, true)) {
            try {
                Environment environment = SpringUtil.getBean(Environment.class);
                String configured = null == environment ? null : environment.getProperty(MAX_DOWNLOAD_BYTES_KEY);
                if (null != configured && !configured.trim().isEmpty()) {
                    maxDownloadBytes = Long.parseLong(configured.trim());
                }
            } catch (Exception e) {
                // no container (a unit test), or a value that is not a number: the default stands
            }
        }
        return maxDownloadBytes;
    }

    /** For the tests: forgets the configured cap so the next download asks the Environment again. */
    static void reloadMaxDownloadBytes() {
        LIMIT_LOADED.set(false);
        maxDownloadBytes = DEFAULT_MAX_DOWNLOAD_BYTES;
    }

    private final ScriptResponseOverride override;

    public RespVarModule(ScriptResponseOverride override) {
        this.override = override;
    }

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    /** The override this module records into. */
    public ScriptResponseOverride override() {
        return override;
    }

    /**
     * Adds a response header (a second value of the same name replaces the first). The container-owned headers
     * — Content-Length, Transfer-Encoding, Host, Connection — are refused: the call answers false and logs one
     * WARN naming the header; everything else answers true.
     */
    @Comment("comment.resp.header")
    public boolean header(@Comment("comment.param.headerName") String name,
                          @Comment("comment.param.headerValue") String value) {
        if (!override.header(name, value)) {
            log.warn("resp.header refused [{}]: the container owns this header", name);
            return false;
        }
        return true;
    }

    /**
     * The HTTP status code of the answer (the last call wins). A non-2xx status written this way is the
     * script's own decision — it is recorded in the access record with that status and does not raise the
     * failure alarm, unlike an exception escaping the script.
     */
    @Comment("comment.resp.status")
    public void status(@Comment("comment.param.statusCode") int status) {
        if (status < 100 || status > 599) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "resp.status: not an HTTP status code: " + status);
        }
        override.status(status);
    }

    /**
     * Answers a raw body in place of the serialized result: the text as it is, with the content type given
     * (UTF-8 when null). Such a response never enters the API's response cache. A later call replaces an
     * earlier one; an {@code exit} after it wins.
     */
    @Comment("comment.resp.text")
    public void text(@Comment("comment.param.bodyValue") String body,
                     @Comment("comment.param.contentType") String contentType) {
        override.text(body, contentType);
    }

    /** Same with UTF-8. */
    @Comment("comment.resp.text")
    public void text(@Comment("comment.param.bodyValue") String body) {
        override.text(body, "text/plain; charset=UTF-8");
    }

    /**
     * Redirects to the location in place of the serialized result: the status is 302 unless the script names
     * another 3xx (301, 303, 307, 308); anything else is an argument error. Not cached either.
     */
    @Comment("comment.resp.redirect")
    public void redirect(@Comment("comment.param.targetUrl") String location,
                         @Comment("comment.param.statusCode") Integer status) {
        if (null == location || location.isEmpty()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "resp.redirect: a location is required");
        }
        if (null != status && (status < 300 || status > 308)) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "resp.redirect: the status must be a 3xx (300–308), not " + status);
        }
        override.redirect(location, status);
    }

    /** Same with 302. */
    @Comment("comment.resp.redirect")
    public void redirect(@Comment("comment.param.targetUrl") String location) {
        redirect(location, null);
    }

    /**
     * Ends the script's answer with a business code of the script's choosing: the response becomes
     * {@code {code, message, data}} with the HTTP status 200 (or the one {@link #status} set). Nothing is
     * thrown — no ERROR stack in the log, no failure alarm — the code is the script's answer to the caller,
     * like {@code 4001 insufficient balance}. DataPoly's own codes are 0 (success) and the 1xxx family of
     * {@code ResponseErrorCode}; a script's codes should start at 4000 so they never collide. The script keeps
     * running after the call: a {@code return} right after is the usual spelling.
     */
    @Comment("comment.resp.exit")
    public void exit(@Comment("comment.param.statusCode") int code,
                     @Comment("comment.param.message") String message,
                     @Comment("comment.param.paramValue") Object data) {
        override.exit(code, message, data);
    }

    /** Same without data. */
    @Comment("comment.resp.exit")
    public void exit(@Comment("comment.param.statusCode") int code,
                     @Comment("comment.param.message") String message) {
        exit(code, message, null);
    }

    /**
     * Answers the bytes as a file download in place of the serialized result: {@code Content-Disposition:
     * attachment} with the filename made safe (path separators, control characters and quotes dropped), the
     * content type as given ({@code application/octet-stream} when null). The whole content is in memory, so
     * one download may be at most {@value #MAX_DOWNLOAD_BYTES_KEY} bytes (0 or less: no limit) — more is an
     * argument error. Not cached. The sources are what a script holds: {@code req.getFile('f').bytes()}, the
     * {@code http} module's {@code expectBytes()} answer, a BLOB column, text it built.
     */
    @Comment("comment.resp.download")
    public void download(@Comment("comment.param.bodyValue") byte[] content,
                         @Comment("comment.param.filename") String filename,
                         @Comment("comment.param.contentType") String contentType) {
        long limit = maxDownloadBytes();
        if (limit > 0 && null != content && content.length > limit) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "resp.download: the content is " + content.length + " bytes, over the limit of " + limit
                            + " (" + MAX_DOWNLOAD_BYTES_KEY + ")");
        }
        override.download(content, filename, contentType);
    }

    /** Same with the content type the servlet picks ({@code application/octet-stream}). */
    @Comment("comment.resp.download")
    public void download(@Comment("comment.param.bodyValue") byte[] content,
                         @Comment("comment.param.filename") String filename) {
        download(content, filename, null);
    }

    /** The text (UTF-8) as a file download with the given content type. */
    @Comment("comment.resp.download")
    public void download(@Comment("comment.param.bodyValue") String text,
                         @Comment("comment.param.filename") String filename,
                         @Comment("comment.param.contentType") String contentType) {
        download(null == text ? new byte[0] : text.getBytes(StandardCharsets.UTF_8), filename, contentType);
    }

    /** The text (UTF-8) as a {@code text/plain; charset=UTF-8} file download. */
    @Comment("comment.resp.download")
    public void download(@Comment("comment.param.bodyValue") String text,
                         @Comment("comment.param.filename") String filename) {
        download(text, filename, "text/plain; charset=UTF-8");
    }
}
