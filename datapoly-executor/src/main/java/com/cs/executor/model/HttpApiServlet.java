// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.model;

import com.cs.common.dto.ResultEntity;
import com.cs.common.enums.DataTypeFormatEnum;
import com.cs.core.exec.ApiAssignmentCache;
import com.cs.core.exec.ApiExecuteService;
import com.cs.core.exec.module.ScriptResponseOverride;
import com.cs.core.util.JacksonUtils;
import com.cs.persistence.entity.ApiAssignmentEntity;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public class HttpApiServlet extends HttpServlet {

    private ApiExecuteService apiExecuteService;
    private boolean printSqlLog;

    public HttpApiServlet(ApiExecuteService apiExecuteService, boolean printSqlLog) {
        this.apiExecuteService = apiExecuteService;
        this.printSqlLog = printSqlLog;
    }

    private void process(HttpServletRequest request, HttpServletResponse response) throws IOException {
        ApiAssignmentEntity apiConfigEntity = ApiAssignmentCache.get();
        ApiExecuteService.ExecutedResponse executed = apiExecuteService.executeWithResponse(apiConfigEntity, request, printSqlLog);
        ScriptResponseOverride override = executed.getOverride();
        // the access record reads it: a status the script set itself is its answer, not a failure to alarm about
        request.setAttribute(ScriptResponseOverride.REQUEST_ATTRIBUTE, override);

        // status and headers first: they apply to every kind of answer
        response.setStatus(override.effectiveStatus());
        for (Map.Entry<String, String> header : override.getHeaders().entrySet()) {
            response.setHeader(header.getKey(), header.getValue());
        }

        if (override.isRaw()) {
            writeRaw(override, response);
            return;
        }

        ResultEntity result = executed.getEntity();
        // Read USE_SYSTEM_RESPONSE_FORMAT from the responseFormat config
        String useSystemResponseFormat = apiConfigEntity.getResponseFormat().get(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT);
        boolean useSystemFormat = !"false".equalsIgnoreCase(useSystemResponseFormat);

        String json;
        if (useSystemFormat) {
            // Return the full ResultEntity
            json = JacksonUtils.toJsonStr(result, apiConfigEntity.getResponseFormat());
        } else {
            // Return only the data part
            json = JacksonUtils.toJsonStr(result.getData(), apiConfigEntity.getResponseFormat());
        }

        response.getWriter().append(json);
    }

    /**
     * A raw body or a redirect in place of the serialized result. A redirect carries a Location header and no
     * body; a text body goes out with the content type the script named (UTF-8 otherwise). The status of a
     * redirect is the script's (302 by default); the one of a text is the script's or 200. A download carries the
     * safe {@code Content-Disposition} the override composed and its bytes whole.
     */
    private void writeRaw(ScriptResponseOverride override, HttpServletResponse response) throws IOException {
        if (ScriptResponseOverride.Kind.REDIRECT == override.getKind()) {
            response.setHeader("Location", override.getRedirectLocation());
            response.setContentLength(0);
            return;
        }
        if (ScriptResponseOverride.Kind.DOWNLOAD == override.getKind()) {
            byte[] content = override.getDownloadContent();
            response.setHeader("Content-Disposition", override.contentDisposition());
            String downloadType = override.getContentType();
            response.setContentType(null == downloadType ? "application/octet-stream" : downloadType);
            response.setContentLength(content.length);
            response.getOutputStream().write(content);
            return;
        }
        String body = null == override.getTextBody() ? "" : override.getTextBody();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String contentType = override.getContentType();
        response.setContentType(null == contentType ? "text/plain; charset=UTF-8" : contentType);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        process(req, resp);
    }

    @Override
    protected void doHead(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        process(req, resp);
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        process(req, resp);
    }

    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        process(req, resp);
    }

    @Override
    protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        process(req, resp);
    }
}
