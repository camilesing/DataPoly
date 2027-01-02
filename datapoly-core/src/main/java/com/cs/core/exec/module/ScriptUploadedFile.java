// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * A file a {@code multipart/form-data} request carried, as {@code req.getFile(name)} / {@code req.getFiles(name)}
 * hand it to a script (F3): read into memory once, whole, when the request was parsed — the servlet part's stream
 * is gone by then, and nothing here can reach the file system, the request again or the container. {@code filename}
 * is what the client submitted, for display only: it is never used as a path.
 */
public final class ScriptUploadedFile {

    private final String name;
    private final String filename;
    private final String contentType;
    private final byte[] content;

    public ScriptUploadedFile(String name, String filename, String contentType, byte[] content) {
        this.name = name;
        this.filename = filename;
        this.contentType = contentType;
        this.content = null == content ? new byte[0] : content;
    }

    /** The name of the form part the file came under. */
    public String getName() {
        return name;
    }

    /** The file name the client submitted; for display only. */
    public String getFilename() {
        return filename;
    }

    public String getContentType() {
        return contentType;
    }

    /** The size in bytes. */
    public long getSize() {
        return content.length;
    }

    /** The whole content; a copy, so a script cannot change what another read of this file sees. */
    public byte[] bytes() {
        return content.clone();
    }

    /** The content as UTF-8 text. */
    public String text() {
        return text(StandardCharsets.UTF_8);
    }

    /** The content as text in the named charset; an unknown charset name is an argument error. */
    public String text(String charset) {
        return text(Charset.forName(charset));
    }

    private String text(Charset charset) {
        return new String(content, charset);
    }

    @Override
    public String toString() {
        // no content: the file is written into the debug panel and the server log through its container
        return "ScriptUploadedFile{name=" + name + ", filename=" + filename + ", contentType=" + contentType
                + ", size=" + content.length + "}";
    }
}
