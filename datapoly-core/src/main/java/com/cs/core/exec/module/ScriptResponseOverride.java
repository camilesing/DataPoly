// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a script decided about the response through the {@code resp} module. One instance per execution
 * (the executor's {@code ScriptExecutorService} news it with the module, like the http module's builder state);
 * the executor reads it after the engine answered and writes the response accordingly. Immutable once the
 * script is through: {@link RespVarModule} records, this class answers.
 *
 * <ul>
 *   <li>{@code exit(code, message[, data])}: the answer becomes a {@code ResultEntity} with the script's business
 *       code — no exception, no ERROR stack, no failure alarm (the HTTP status stays 200);</li>
 *   <li>{@code text(body, contentType)} / {@code redirect(url[, status])}: the raw body or the Location replace
 *       the serialized {@code ResultEntity}; such a response never enters the API's response cache, whose values
 *       are {@code ResultEntity}s;</li>
 *   <li>{@code download(bytes|text, filename[, contentType])}: the bytes as a file download (Content-Disposition
 *       attachment, the filename made safe here, RFC 6266 with a UTF-8 {@code filename*} beside the ASCII one);
 *       not cached either;</li>
 *   <li>{@code header(name, value)} / {@code status(code)}: applied on top of whatever the answer is.</li>
 * </ul>
 */
public final class ScriptResponseOverride {

    /** Request attribute the executor publishes the override under, for the access record: a non-200 status the script set itself is not a failure. */
    public static final String REQUEST_ATTRIBUTE = ScriptResponseOverride.class.getName() + ".override";

    public enum Kind { NONE, EXIT, TEXT, REDIRECT, DOWNLOAD }

    /** Headers the container owns: a script cannot set them, whatever it asks for. */
    public static final java.util.Set<String> REFUSED_HEADERS = Collections.unmodifiableSet(new java.util.HashSet<>(
            java.util.Arrays.asList("Content-Length", "Transfer-Encoding", "Host", "Connection")));

    private Kind kind = Kind.NONE;
    private Integer exitCode;
    private String exitMessage;
    private Object exitData;
    private String textBody;
    private String contentType;
    private String redirectLocation;
    private int redirectStatus = 302;
    private byte[] downloadContent;
    /** The download's file name as the client will see it: made safe by {@link #safeFilename}. */
    private String downloadFilename;
    private Integer status;
    private final Map<String, String> headers = new LinkedHashMap<>();

    /** An {@code exit} the script asked for: the answer is this entity, not the engine's. */
    public void exit(int code, String message, Object data) {
        this.kind = Kind.EXIT;
        this.exitCode = code;
        this.exitMessage = message;
        this.exitData = data;
    }

    /** A raw body in place of the serialized result. */
    public void text(String body, String contentType) {
        this.kind = Kind.TEXT;
        this.textBody = body;
        this.contentType = contentType;
    }

    /** A redirect in place of the serialized result; 302 unless the script named another 3xx. */
    public void redirect(String location, Integer status) {
        this.kind = Kind.REDIRECT;
        this.redirectLocation = location;
        this.redirectStatus = null == status ? 302 : status;
    }

    /**
     * A file download in place of the serialized result: the whole content in memory, the filename made safe,
     * the content type as given (null: the servlet answers {@code application/octet-stream}). A later call
     * replaces an earlier one; an {@code exit} after it wins.
     */
    public void download(byte[] content, String filename, String contentType) {
        this.kind = Kind.DOWNLOAD;
        this.downloadContent = null == content ? new byte[0] : content;
        this.downloadFilename = safeFilename(filename);
        this.contentType = contentType;
    }

    /**
     * The file name a download carries: the last path segment only (no {@code /} or {@code \}), without control
     * characters, quotes or backslashes, trimmed to 120 characters; {@code download} when nothing is left. The
     * name is for display only — the client never becomes a path — but a header value still must not carry
     * what could break it or a naive client.
     */
    public static String safeFilename(String name) {
        if (null == name) {
            return "download";
        }
        String segment = name;
        int cut = Math.max(segment.lastIndexOf('/'), segment.lastIndexOf('\\'));
        if (cut >= 0) {
            segment = segment.substring(cut + 1);
        }
        StringBuilder safe = new StringBuilder(segment.length());
        for (int i = 0; i < segment.length() && safe.length() < 120; i++) {
            char c = segment.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '"' || c == '\\' || c == '*') {
                continue;
            }
            safe.append(c);
        }
        String trimmed = safe.toString().trim();
        return trimmed.isEmpty() ? "download" : trimmed;
    }

    /**
     * The {@code Content-Disposition} value of a download (RFC 6266): the ASCII name in {@code filename="…"}
     * (non-ASCII characters replaced, so every client shows something) and the UTF-8 name percent-encoded in
     * {@code filename*=UTF-8''…} (RFC 5987) when the safe name is not plain ASCII.
     */
    public String contentDisposition() {
        String ascii = downloadFilename.replaceAll("[^\\x20-\\x7E]", "_").replace("\"", "'");
        if (ascii.trim().isEmpty() || ascii.replace("_", "").trim().isEmpty()) {
            ascii = "download";
        }
        StringBuilder value = new StringBuilder("attachment; filename=\"").append(ascii).append('\"');
        if (!ascii.equals(downloadFilename)) {
            value.append("; filename*=UTF-8''");
            StringBuilder encoded = new StringBuilder(downloadFilename.length() * 3);
            for (byte b : downloadFilename.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
                int c = b & 0xff;
                boolean unreserved = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '.' || c == '_' || c == '~';
                if (unreserved) {
                    encoded.append((char) c);
                } else {
                    encoded.append('%').append(String.format("%02X", c));
                }
            }
            value.append(encoded);
        }
        return value.toString();
    }

    /** The HTTP status code of the answer; only the last call counts. */
    public void status(int status) {
        this.status = status;
    }

    /**
     * A response header; a refused one (container-owned, {@link #REFUSED_HEADERS}) is dropped with the
     * caller's WARN. Returns false when refused.
     */
    public boolean header(String name, String value) {
        if (null == name || REFUSED_HEADERS.contains(name)) {
            return false;
        }
        headers.put(name, value);
        return true;
    }

    public Kind getKind() {
        return kind;
    }

    public boolean isExit() {
        return Kind.EXIT == kind;
    }

    public boolean isRaw() {
        return Kind.TEXT == kind || Kind.REDIRECT == kind || Kind.DOWNLOAD == kind;
    }

    public boolean isDownload() {
        return Kind.DOWNLOAD == kind;
    }

    /** The download's content; a copy, as large as the script made it. */
    public byte[] getDownloadContent() {
        return null == downloadContent ? new byte[0] : downloadContent.clone();
    }

    /** The download's file name, safe for the header; null unless {@link #download} set one. */
    public String getDownloadFilename() {
        return downloadFilename;
    }

    public long getDownloadSize() {
        return null == downloadContent ? 0 : downloadContent.length;
    }

    public Integer getExitCode() {
        return exitCode;
    }

    public String getExitMessage() {
        return exitMessage;
    }

    public Object getExitData() {
        return exitData;
    }

    public String getTextBody() {
        return textBody;
    }

    /** The content type of a text answer; null unless {@link #text} set one. */
    public String getContentType() {
        return contentType;
    }

    public String getRedirectLocation() {
        return redirectLocation;
    }

    public int getRedirectStatus() {
        return redirectStatus;
    }

    /** The status the script set, null when it did not. */
    public Integer getStatus() {
        return status;
    }

    /** The status the response carries: the script's, the redirect's, or 200. */
    public int effectiveStatus() {
        if (null != status) {
            return status;
        }
        return Kind.REDIRECT == kind ? redirectStatus : 200;
    }

    public Map<String, String> getHeaders() {
        return Collections.unmodifiableMap(headers);
    }

    /** A summary for the debug response: no body beyond the first 4 KB, the headers as set. */
    public Map<String, Object> summary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("kind", kind.name().toLowerCase());
        summary.put("status", effectiveStatus());
        summary.put("headers", headers);
        if (Kind.EXIT == kind) {
            summary.put("code", exitCode);
            summary.put("message", exitMessage);
        } else if (Kind.TEXT == kind) {
            summary.put("contentType", contentType);
            summary.put("body", null == textBody ? null
                    : textBody.substring(0, Math.min(textBody.length(), 4096)));
            summary.put("truncated", null != textBody && textBody.length() > 4096);
        } else if (Kind.REDIRECT == kind) {
            summary.put("location", redirectLocation);
        } else if (Kind.DOWNLOAD == kind) {
            // the file's name, type and size; the content never enters the summary
            summary.put("filename", downloadFilename);
            summary.put("contentType", null == contentType ? "application/octet-stream" : contentType);
            summary.put("size", getDownloadSize());
        }
        return summary;
    }
}
