// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import com.cs.common.dto.BaseParam;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.expression.MapAccessor;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.DataBindingPropertyAccessor;
import org.springframework.expression.spel.support.SimpleEvaluationContext;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The one judge of an interface parameter's declared validation (round 3, B): a regex the value must fully match
 * (every element of an array) and a SpEL expression over {@code #value} that must answer {@code true} (scalars
 * only). The expression runs in the same read-only context the cache key expressions use ({@link SpelUtils}):
 * variables and property access, no types, constructors or bean references. A value that is null passes — whether
 * it may be absent is the required flag's business — and an expression that fails to evaluate counts as a refusal.
 */
@Slf4j
public final class ParamValidator {

    /** Either declaration at most this long: a validation is a line, not a program. */
    public static final int MAX_LENGTH = 2000;

    private static final ExpressionParser PARSER = new SpelExpressionParser();
    /** {@code T(…)} and {@code new …} in an expression: parseable, but nothing this context can ever evaluate. */
    private static final java.util.regex.Pattern TYPE_OR_CONSTRUCTOR =
            java.util.regex.Pattern.compile("(?s)\\bT\\s*\\(|\\bnew\\s+[A-Za-z_]");
    /** Compiled regexes by text; bounded, cleared whole when full. */
    private static final ConcurrentHashMap<String, Pattern> PATTERNS = new ConcurrentHashMap<>();

    private ParamValidator() {
    }

    /**
     * Save-time check of a declaration: its length, a regex that compiles, an expression that parses, and a default
     * value that passes its own validation. An unusable one is an argument error naming the parameter and the reason.
     */
    public static void checkDeclaration(BaseParam param) {
        String name = StringUtils.defaultIfBlank(param.getName(), "?");
        String regex = param.getValidationRegex();
        String expr = param.getValidationExpr();
        for (String declaration : new String[]{regex, expr}) {
            if (null != declaration && declaration.length() > MAX_LENGTH) {
                throw invalid(name, "longer than " + MAX_LENGTH + " characters");
            }
        }
        if (StringUtils.isNotBlank(regex)) {
            try {
                PATTERNS.computeIfAbsent(regex, Pattern::compile);
            } catch (PatternSyntaxException e) {
                throw invalid(name, "the regex does not compile: " + e.getDescription());
            }
        }
        if (StringUtils.isNotBlank(expr)) {
            // parseable, yet never usable here: the read-only context has no types and no constructors, so a
            // request would be refused every time — better refused once, at save
            if (TYPE_OR_CONSTRUCTOR.matcher(expr).find()) {
                throw invalid(name, "the expression may not reference a type (T(...)) or call a constructor (new ...)");
            }
            try {
                PARSER.parseExpression(expr);
            } catch (RuntimeException e) {
                throw invalid(name, "the expression does not parse: " + e.getMessage());
            }
        }
        String defaultValue = param.getDefaultValue();
        if (StringUtils.isBlank(defaultValue) || (StringUtils.isBlank(regex) && StringUtils.isBlank(expr))) {
            return;
        }
        Object converted;
        try {
            converted = null == param.getType() ? defaultValue : param.getType().getConverter().apply(defaultValue);
        } catch (RuntimeException e) {
            // a default the type cannot hold is reported where defaults are checked; nothing to validate here
            return;
        }
        if (!isValid(regex, expr, converted)) {
            throw invalid(name, "the default value does not pass its own validation");
        }
    }

    /** Whether the value passes the declarations; a null passes, an array needs every element to match the regex. */
    public static boolean isValid(BaseParam param, Object value) {
        return null == param || isValid(param.getValidationRegex(), param.getValidationExpr(), value);
    }

    public static boolean isValid(String regex, String expr, Object value) {
        if (null == value) {
            return true;
        }
        if (StringUtils.isNotBlank(regex)) {
            if (value instanceof Collection) {
                for (Object element : (Collection<?>) value) {
                    if (null != element && !matches(regex, element)) {
                        return false;
                    }
                }
            } else if (!matches(regex, value)) {
                return false;
            }
        }
        if (StringUtils.isNotBlank(expr) && !(value instanceof Collection)) {
            try {
                SimpleEvaluationContext context = SimpleEvaluationContext
                        .forPropertyAccessors(DataBindingPropertyAccessor.forReadOnlyAccess(), new MapAccessor())
                        .build();
                context.setVariable("value", value);
                return Boolean.TRUE.equals(PARSER.parseExpression(expr).getValue(context));
            } catch (RuntimeException e) {
                // a value the expression cannot compare is refused; the text of either never reaches the log
                log.warn("A parameter validation expression did not evaluate: {}", e.getClass().getSimpleName());
                return false;
            }
        }
        return true;
    }

    private static boolean matches(String regex, Object value) {
        Pattern pattern = PATTERNS.computeIfAbsent(regex, Pattern::compile);
        if (PATTERNS.size() > 1024) {
            PATTERNS.clear();
        }
        return pattern.matcher(String.valueOf(value)).matches();
    }

    private static CommonException invalid(String name, String reason) {
        return new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.param.validation.invalid", name, reason);
    }
}
