// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import groovy.json.JsonOutput;
import groovy.json.JsonSlurper;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON for scripts: {@code json.parse(text)} and {@code json.stringify(obj)}.
 *
 * <p>A module of its own rather than {@code groovy.json} on the sandbox's allowlist: {@link JsonSlurper} carries
 * {@code parse(File)} / {@code parse(URL)} / {@code parse(Path)} and {@link JsonOutput} takes writers, and the
 * allowlist would have to prove that the type rules refuse each of them; the module offers exactly the two
 * operations a script needs and nothing else. {@code groovy.json} stays outside the allowlist (ScriptSandboxBypassTest
 * pins it), so the package on the classpath widens nothing.
 *
 * <p>{@link #parse} answers the JDK's own containers — {@code HashMap} / {@code ArrayList} at every level, never
 * {@code groovy.json.internal.LazyMap} — with the values as the slurper made them: a decimal is a BigDecimal, an
 * integer an Integer or a Long by size, a string a String, {@code true}/{@code false}/{@code null} themselves.
 * Two things are the slurper's and are pinned rather than hidden: an integer past the Long range is read as a Long
 * and overflows (it does not widen to a BigInteger — pass very large numbers as strings), and text after the first
 * value is ignored. Text that is not JSON at all is an argument error, not the slurper's own exception.
 */
@NoArgsConstructor
@Service
@Module(JsonVarModule.VAR_NAME)
public class JsonVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "json";

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    /**
     * The JSON text as plain JDK containers and values; {@code null} text answers {@code null}. An empty text,
     * a malformed object or anything else the slurper cannot read is an argument error naming the position.
     */
    @Comment("comment.json.parse")
    public Object parse(@Comment("comment.param.text") String text) {
        if (null == text) {
            return null;
        }
        Object parsed;
        try {
            parsed = new JsonSlurper().parseText(text);
        } catch (RuntimeException e) { // JsonException, the slurper's own, is one
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "json.parse: the text is not valid JSON: " + e.getMessage());
        }
        return plain(parsed);
    }

    /**
     * The JSON text of a value: a map, a list, a string, a number, a boolean, {@code null}, or a bean by its
     * properties — compact, as {@code JsonOutput.toJson} writes it. A value the writer cannot describe (a closure,
     * for one) fails with its own exception.
     */
    @Comment("comment.json.stringify")
    public String stringify(@Comment("comment.param.obj") Object value) {
        return JsonOutput.toJson(value);
    }

    /** Every container of the slurper's answer as the JDK's own: LazyMap to HashMap, its lists to ArrayList, recursively. */
    static Object plain(Object value) {
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            Map<Object, Object> copy = new HashMap<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(plain(entry.getKey()), plain(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof List) {
            List<?> list = (List<?>) value;
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(plain(item));
            }
            return copy;
        }
        return value;
    }
}
