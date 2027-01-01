// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import lombok.extern.slf4j.Slf4j;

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
}
