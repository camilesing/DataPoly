// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing.fixtures;

import com.cs.common.dto.BaseParam;
import com.cs.common.dto.ItemParam;
import com.cs.common.enums.ParamLocationEnum;
import com.cs.common.enums.ParamTypeEnum;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Builders for the parameter declarations ({@link ItemParam} and its {@link BaseParam} children) the
 * API and data-task tests set up: a declaration in one expression instead of a block of setters.
 * Whatever a builder does not mention stays as a fresh declaration has it, so a test reads exactly
 * which fields it cares about.
 */
public final class ItemParams {

    private ItemParams() {
    }

    /** A declaration of only a name and a type. */
    public static ItemParam bare(String name, ParamTypeEnum type) {
        ItemParam param = new ItemParam();
        param.setName(name);
        param.setType(type);
        return param;
    }

    /** A parameter of {@code type} taken from {@code location}, single or many, mandatory or not. */
    public static ItemParam of(String name, ParamTypeEnum type, ParamLocationEnum location,
                               boolean isArray, boolean required) {
        ItemParam param = bare(name, type);
        param.setLocation(location);
        param.setIsArray(isArray);
        param.setRequired(required);
        return param;
    }

    /** A STRING parameter taken from {@code location}, mandatory or not. */
    public static ItemParam string(String name, ParamLocationEnum location, boolean required) {
        return of(name, ParamTypeEnum.STRING, location, false, required);
    }

    /** An OBJECT parameter taken from {@code location} holding the given children. */
    public static ItemParam object(String name, ParamLocationEnum location, BaseParam... children) {
        ItemParam param = bare(name, ParamTypeEnum.OBJECT);
        param.setLocation(location);
        param.setChildren(new ArrayList<>(Arrays.asList(children)));
        return param;
    }

    /** A child of an OBJECT parameter: a plain leaf of {@code type}. */
    public static BaseParam child(String name, ParamTypeEnum type) {
        BaseParam child = new BaseParam();
        child.setName(name);
        child.setType(type);
        return child;
    }

    /** A data-task parameter whose values may be picked from a stored enum dictionary. */
    public static ItemParam enumParam(String name, ParamTypeEnum type) {
        ItemParam param = bare(name, type);
        param.setIsEnum(true);
        return param;
    }

    /** {@code param} with a default value. */
    public static ItemParam withDefault(ItemParam param, String defaultValue) {
        param.setDefaultValue(defaultValue);
        return param;
    }

    /** {@code param} with a description. */
    public static ItemParam withRemark(ItemParam param, String remark) {
        param.setRemark(remark);
        return param;
    }

    /** {@code param} as an array. */
    public static ItemParam asArray(ItemParam param) {
        param.setIsArray(true);
        return param;
    }
}
