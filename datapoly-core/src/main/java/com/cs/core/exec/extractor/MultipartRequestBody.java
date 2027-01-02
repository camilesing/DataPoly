// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.extractor;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.exec.module.ScriptUploadedFile;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import org.springframework.http.MediaType;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code multipart/form-data} body of an API request, read once (F3): its form fields join the parameter table
 * the way an {@code application/x-www-form-urlencoded} body does (name to its values, as text), and its file parts go
 * to the request view for {@code req.getFile} / {@code req.getFiles} — never into the parameter table. The container
 * parses the parts (the API servlet carries the multipart configuration; the limits are Spring's
 * {@code spring.servlet.multipart.max-file-size / max-request-size}, and a request beyond them is refused by the
 * container as too large); what the script may read into memory altogether is bounded by the caller's limit.
 */
public final class MultipartRequestBody {

    private final Map<String, Object> fields;
    private final Map<String, List<ScriptUploadedFile>> files;

    private MultipartRequestBody(Map<String, Object> fields, Map<String, List<ScriptUploadedFile>> files) {
        this.fields = Collections.unmodifiableMap(fields);
        this.files = Collections.unmodifiableMap(files);
    }

    /** Whether the request is a {@code multipart/form-data} one; a malformed content type is not (the body reader refuses it by name). */
    public static boolean isMultipart(HttpServletRequest request) {
        String contentType = request.getContentType();
        if (null == contentType) {
            return false;
        }
        try {
            MediaType mediaType = MediaType.parseMediaType(contentType);
            return MediaType.MULTIPART_FORM_DATA.getType().equals(mediaType.getType())
                    && MediaType.MULTIPART_FORM_DATA.getSubtype().equals(mediaType.getSubtype());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Reads the parts. A servlet without a multipart configuration (the executor started with multipart support
     * off) and a request beyond the container's limits are the caller's to know: both are argument errors.
     *
     * @param maxFileBytes the files of the request altogether, in bytes; more is an argument error. Zero or less: no limit of the
     *                  script's own (the container's limits still apply)
     */
    public static MultipartRequestBody read(HttpServletRequest request, long maxFileBytes) throws IOException {
        Collection<Part> parts;
        try {
            parts = request.getParts();
        } catch (ServletException e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.body.multipart.unsupported");
        } catch (IllegalStateException e) {
            // the container's own limits: a file or the whole request larger than the multipart configuration allows
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.body.file.too_large");
        }
        Map<String, Object> fields = new HashMap<>();
        Map<String, List<ScriptUploadedFile>> files = new LinkedHashMap<>();
        long total = 0;
        for (Part part : parts) {
            String name = part.getName();
            if (null == name) {
                continue;
            }
            String filename = part.getSubmittedFileName();
            if (null == filename) {
                String value = StreamUtils.copyToString(part.getInputStream(), charsetOf(part));
                ((List<String>) fields.computeIfAbsent(name, key -> new ArrayList<String>())).add(value);
                continue;
            }
            byte[] content = StreamUtils.copyToByteArray(part.getInputStream());
            total += content.length;
            if (maxFileBytes > 0 && total > maxFileBytes) {
                throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.body.file.too_large");
            }
            files.computeIfAbsent(name, key -> new ArrayList<>())
                    .add(new ScriptUploadedFile(name, filename, part.getContentType(), content));
        }
        return new MultipartRequestBody(fields, files);
    }

    private static Charset charsetOf(Part part) {
        String contentType = part.getContentType();
        if (null != contentType) {
            try {
                Charset charset = MediaType.parseMediaType(contentType).getCharset();
                if (null != charset) {
                    return charset;
                }
            } catch (IllegalArgumentException e) {
                // a content type the parser cannot read: UTF-8, like a part without one
            }
        }
        return StandardCharsets.UTF_8;
    }

    /** The form fields: name to its values as text, the shape the form body reader answers. */
    public Map<String, Object> getFields() {
        return fields;
    }

    /** The files: the part's name to the files submitted under it, in the order they came. */
    public Map<String, List<ScriptUploadedFile>> getFiles() {
        return files;
    }
}
