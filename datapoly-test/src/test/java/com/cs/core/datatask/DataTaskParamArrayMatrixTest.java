// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.dto.ItemParam;
import com.cs.common.enums.ParamTypeEnum;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What an array-declared parameter binds from the raw wire value: a JSON array text, a comma-separated
 * text with the elements' spaces trimmed, a bare value, a bracketed text that is no JSON (split on
 * commas with the brackets as data), quotes kept unless they wrap the whole element, blank elements
 * dropped — every element converted to the declared type.
 */
@RunWith(Parameterized.class)
public class DataTaskParamArrayMatrixTest {

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] submissions() {
        return new Object[][]{
                {"a JSON array text", "names", ParamTypeEnum.STRING, "[\"燕文\", \"顺友\"]", Arrays.asList("燕文", "顺友")},
                {"a comma-separated text with spaces", "names", ParamTypeEnum.STRING, " 燕文 , 顺友 ", Arrays.asList("燕文", "顺友")},
                {"a bare value", "names", ParamTypeEnum.STRING, "燕文", Collections.singletonList("燕文")},
                {"a JSON array whose elements keep embedded commas", "names", ParamTypeEnum.STRING, "[\"a,b\",\"c\"]",
                        Arrays.asList("a,b", "c")},
                {"a JSON array of numbers for a LONG array", "ids", ParamTypeEnum.LONG, "[1,2,3]", Arrays.asList(1L, 2L, 3L)},
                {"a bracketed text that is no JSON and does not close", "names", ParamTypeEnum.STRING, "[a,b",
                        Arrays.asList("[a", "b")},
                {"a bracketed text that does not parse as JSON", "names", ParamTypeEnum.STRING, "[x,y]",
                        Arrays.asList("[x", "y]")},
                {"quotes kept unless they wrap the whole element", "names", ParamTypeEnum.STRING, "\"a\" , b\"c",
                        Arrays.asList("a", "b\"c")},
                {"blank elements dropped from a comma list", "names", ParamTypeEnum.STRING, "a , , b", Arrays.asList("a", "b")},
                {"a list of numbers as text for a LONG array", "ids", ParamTypeEnum.LONG, Arrays.asList("1", "2"),
                        Arrays.asList(1L, 2L)},
        };
    }

    private final String name;
    private final ParamTypeEnum type;
    private final Object raw;
    private final List<?> expected;

    public DataTaskParamArrayMatrixTest(String caseName, String name, ParamTypeEnum type, Object raw, List<?> expected) {
        this.name = name;
        this.type = type;
        this.raw = raw;
        this.expected = expected;
    }

    private static ItemParam array(String name, ParamTypeEnum type, boolean required) {
        ItemParam param = new ItemParam();
        param.setName(name);
        param.setType(type);
        param.setIsArray(true);
        param.setRequired(required);
        param.setChildren(Collections.emptyList());
        return param;
    }

    @Test
    public void bindsToList() {
        Map<String, Object> body = new HashMap<>();
        body.put(name, raw);

        Map<String, Object> bound = DataTaskParamBinder.bind(
                Collections.singletonList(array(name, type, false)), body);

        Assert.assertEquals(name + " <- " + raw, expected, bound.get(name));
    }
}
