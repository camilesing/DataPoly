// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.Comment;
import com.cs.core.exec.annotation.Module;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.StringReader;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * YAML for scripts: {@code yaml.parse(text)} and {@code yaml.stringify(obj)} (round 3, A4) — the {@code json}
 * module's sibling. A module of its own rather than {@code org.yaml.snakeyaml} on the sandbox's allowlist: the
 * library's constructors can build arbitrary objects from global tags and its loaders read files, URLs and streams;
 * the module reads text through snakeyaml's {@link SafeConstructor} with the limits set once here, and the package
 * stays outside the allowlist.
 *
 * <p>Values as the safe constructor makes them, with one change: a decimal is a {@link BigDecimal} built from its
 * text (never a Double), as {@code json.parse} answers decimals. Integers are Integer, Long or BigInteger by size,
 * timestamps {@link Date}s, {@code yes / no / on / off} booleans (YAML 1.1, snakeyaml's default resolver), quoted
 * scalars strings. Mappings are {@link LinkedHashMap}s in document order, sequences {@link ArrayList}s; several
 * documents in one stream answer a List. An alias answers a copy, so two anchors never share one container.
 *
 * <p>Refused, each as an argument error: duplicate keys, global tags ({@code !!com.example.Class}), more than
 * {@value #MAX_ALIASES} collection aliases (the anchor bomb), deeper than {@value #MAX_DEPTH} levels, more than
 * {@value #MAX_CHARS} characters, and text that is not YAML.
 */
@NoArgsConstructor
@Service
@Module(YamlVarModule.VAR_NAME)
public class YamlVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "yaml";

    static final int MAX_CHARS = 10 * 1024 * 1024;
    static final int MAX_ALIASES = 50;
    static final int MAX_DEPTH = 50;

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    /** The document(s) as plain containers and values; {@code null} text answers {@code null}. */
    @Comment("comment.yaml.parse")
    public Object parse(@Comment("comment.param.text") String text) {
        if (null == text) {
            return null;
        }
        if (text.length() > MAX_CHARS) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                    "yaml.parse: the text is " + text.length() + " characters, over the limit of " + MAX_CHARS);
        }
        if (text.trim().isEmpty()) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "yaml.parse: the text is empty");
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(MAX_ALIASES);
        options.setNestingDepthLimit(MAX_DEPTH);
        options.setCodePointLimit(MAX_CHARS);
        options.setAllowRecursiveKeys(false);
        try {
            List<Object> documents = new ArrayList<>(2);
            for (Object document : new Yaml(new BigDecimalConstructor(options)).loadAll(new StringReader(text))) {
                documents.add(document);
            }
            if (documents.isEmpty()) {
                return null;
            }
            return copy(documents.size() == 1 ? documents.get(0) : documents);
        } catch (RuntimeException e) { // snakeyaml's Scanner / Parser / Composer / Constructor exceptions, DuplicateKeyException
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "yaml.parse: " + e.getMessage());
        }
    }

    /**
     * The YAML of a value: a map, a list, a scalar, {@code null} — compact (flow style, one line). A GString becomes
     * a string; a BigDecimal keeps its scale.
     */
    @Comment("comment.yaml.stringify")
    public String stringify(@Comment("comment.param.obj") Object value) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.FLOW);
        options.setWidth(Integer.MAX_VALUE);
        try {
            String dumped = new Yaml(options).dump(copy(value));
            // the writer ends every document with a newline; a one-line answer carries none
            return dumped.endsWith("\n") ? dumped.substring(0, dumped.length() - 1) : dumped;
        } catch (RuntimeException e) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "yaml.stringify: " + e.getMessage());
        }
    }

    /**
     * The safe constructor with decimals as BigDecimal from their text: the float constructor built from the scalar,
     * the library's own for the spellings BigDecimal does not know ({@code .inf}, {@code .nan}).
     */
    static final class BigDecimalConstructor extends SafeConstructor {

        BigDecimalConstructor(LoaderOptions options) {
            super(options);
            yamlConstructors.put(Tag.FLOAT, new ConstructYamlFloat() {
                @Override
                public Object construct(Node node) {
                    String value = constructScalar((ScalarNode) node).replace("_", "").trim();
                    try {
                        return new BigDecimal(value);
                    } catch (NumberFormatException e) {
                        return super.construct(node);
                    }
                }
            });
        }
    }

    /**
     * A copy with the module's own containers (LinkedHashMap / ArrayList, order kept), GStrings as strings, sets as
     * lists — and every shared container of its own, so aliases and repeated references never hand the script one
     * object under two names. Numbers, booleans, strings and dates stay as they are; anything else is left to the
     * library.
     */
    static Object copy(Object value) {
        if (value instanceof Map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                copy.put(copy(entry.getKey()), copy(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof List) {
            List<Object> copy = new ArrayList<>();
            for (Object item : (List<?>) value) {
                copy.add(copy(item));
            }
            return copy;
        }
        if (value instanceof Collection) {
            List<Object> copy = new ArrayList<>();
            for (Object item : (Collection<?>) value) {
                copy.add(copy(item));
            }
            return copy;
        }
        if (value instanceof groovy.lang.GString) {
            return value.toString();
        }
        return value;
    }
}
