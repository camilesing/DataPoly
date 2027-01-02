// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import com.cs.common.dto.BaseParam;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import org.junit.Assert;
import org.junit.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;

/**
 * The parameter validation judge (round 3, B): declarations at save — length, a compiling regex, a parsing expression,
 * a default that passes — and values at run time — full-match regex on scalars and on every element of an array,
 * an expression over #value that must answer true, null passing, a failing evaluation counting as a refusal.
 */
public class ParamValidatorTest {

    private static BaseParam declared(String regex, String expr) {
        BaseParam param = new BaseParam();
        param.setName("amount");
        param.setType(ParamTypeEnum.STRING);
        param.setValidationRegex(regex);
        param.setValidationExpr(expr);
        return param;
    }

    @Test
    public void declarationsAreCheckedAtSave() {
        ParamValidator.checkDeclaration(declared("[a-z]+", "#value == 'ab' || #value == 'cd'"));
        ParamValidator.checkDeclaration(declared(null, null));
        BaseParam bad = declared("([a-z+", null);
        try {
            ParamValidator.checkDeclaration(bad);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            // in a test the message is the key; the parameter's name and the reason are its arguments
            Assert.assertEquals("api.param.validation.invalid", e.getMessage());
        }
        bad.setValidationRegex(null);
        bad.setValidationExpr("#value >");
        try {
            ParamValidator.checkDeclaration(bad);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals("api.param.validation.invalid", e.getMessage());
        }
        bad.setValidationExpr("#");
        try {
            ParamValidator.checkDeclaration(bad);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals("api.param.validation.invalid", e.getMessage());
        }
        StringBuilder long1 = new StringBuilder();
        for (int i = 0; i < ParamValidator.MAX_LENGTH + 1; i++) {
            long1.append('a');
        }
        bad.setValidationExpr(long1.toString());
        try {
            ParamValidator.checkDeclaration(bad);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals("api.param.validation.invalid", e.getMessage());
        }
        // a default must pass its own validation; a default the type cannot hold is left to the default checks
        BaseParam withDefault = declared("[a-z]+", "#value == 'ab' || #value == 'cd'");
        withDefault.setDefaultValue("A");
        try {
            ParamValidator.checkDeclaration(withDefault);
            Assert.fail();
        } catch (CommonException e) {
            Assert.assertEquals("api.param.validation.invalid", e.getMessage());
        }
        withDefault.setDefaultValue("ab");
        ParamValidator.checkDeclaration(withDefault);
        withDefault.setDefaultValue("not-a-long");
        withDefault.setType(ParamTypeEnum.LONG);
        ParamValidator.checkDeclaration(withDefault);
        BaseParam noType = declared("[a-z]+", null);
        noType.setType(null);
        noType.setDefaultValue("ABC");
        try {
            ParamValidator.checkDeclaration(noType);
            Assert.fail("without a type the default is the text");
        } catch (CommonException e) {
            Assert.assertEquals("api.param.validation.invalid", e.getMessage());
        }
    }

    @Test
    public void valuesAreJudgedByRegexAndExpression() {
        Assert.assertTrue("null passes: required-ness is not this check's business",
                ParamValidator.isValid("[a-z]+", "#value > 0", null));
        Assert.assertTrue(ParamValidator.isValid("[a-z]+", null, "abc"));
        Assert.assertFalse("a full match, not a find", ParamValidator.isValid("[a-z]+", null, "ABC"));
        Assert.assertFalse(ParamValidator.isValid("[a-z]+", null, "ab1"));
        Assert.assertTrue("every element of an array", ParamValidator.isValid("[a-z]+", null, Arrays.asList("a", "b")));
        Assert.assertFalse(ParamValidator.isValid("[a-z]+", null, Arrays.asList("a", "B")));
        Assert.assertTrue("a null element passes", ParamValidator.isValid("[a-z]+", null, Arrays.asList("a", null)));
        Assert.assertTrue(ParamValidator.isValid(null, "#value > 0 && #value < 100", 5L));
        Assert.assertFalse(ParamValidator.isValid(null, "#value > 0 && #value < 100", 500L));
        Assert.assertTrue("numbers compare across types", ParamValidator.isValid(null, "#value > 0", new BigDecimal("5.5")));
        Assert.assertTrue("string equality works", ParamValidator.isValid(null, "#value == 'ab'", "ab"));
        Assert.assertFalse(ParamValidator.isValid(null, "#value == 'ab'", "a"));
        Assert.assertFalse("a method call is not resolvable in this context (the cache key expressions' rule): a refusal",
                ParamValidator.isValid(null, "#value.length() >= 2", "ab"));
        Assert.assertFalse(ParamValidator.isValid(null, "#value.matches('a.')", "ab"));
        Assert.assertFalse("a non-boolean answer is a refusal", ParamValidator.isValid(null, "#value + 1", 5L));
        Assert.assertFalse("an evaluation failure is a refusal, never an exception", ParamValidator.isValid(null, "#value > 'x'", 5L));
        Assert.assertFalse("types, constructors and bean references are not for expressions",
                ParamValidator.isValid(null, "T(java.lang.Integer).MAX_VALUE > 0", 5L));
        Assert.assertTrue("the expression is skipped for arrays: the regex alone judges them",
                ParamValidator.isValid("[a-z]+", "#value == 'nope'", Arrays.asList("a", "b")));
        BaseParam param = declared("[a-z]+", "#value == 'ab'");
        Assert.assertTrue(ParamValidator.isValid(param, "ab"));
        Assert.assertFalse(ParamValidator.isValid(param, "a"));
        Assert.assertTrue("no declaration, nothing to judge", ParamValidator.isValid((BaseParam) null, "anything"));
        Assert.assertTrue(ParamValidator.isValid("[a-z]+", null, Collections.emptyList()));
    }
}
