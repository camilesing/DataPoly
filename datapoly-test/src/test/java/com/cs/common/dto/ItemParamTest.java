// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.dto;

import com.cs.common.enums.HttpMethodEnum;
import com.cs.common.enums.ParamTypeEnum;
import com.cs.common.exception.CommonException;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.*;

public class ItemParamTest {

    private ItemParam param(String name, ParamTypeEnum type) {
        ItemParam param = new ItemParam();
        param.setName(name);
        param.setType(type);
        return param;
    }

    @Test
    public void testBlankNameRejected() {
        try {
            param(" ", ParamTypeEnum.STRING).checkValid(HttpMethodEnum.POST);
            fail("blank name must be rejected");
        } catch (CommonException expected) {
        }
    }

    @Test
    public void testObjectInputRequiresBodyMethod() {
        try {
            param("obj", ParamTypeEnum.OBJECT).checkValid(HttpMethodEnum.GET);
            fail("object input on a bodyless method must be rejected");
        } catch (CommonException expected) {
        }
    }

    @Test
    public void testObjectInputWithoutChildrenRejected() {
        try {
            param("obj", ParamTypeEnum.OBJECT).checkValid(HttpMethodEnum.POST);
            fail("object input without children must be rejected");
        } catch (CommonException expected) {
        }
    }

    @Test
    public void testObjectChildWithBlankNameRejected() {
        ItemParam parent = param("obj", ParamTypeEnum.OBJECT);
        parent.setChildren(Collections.singletonList(param(null, ParamTypeEnum.STRING)));
        try {
            parent.checkValid(HttpMethodEnum.POST);
            fail("child with blank name must be rejected");
        } catch (CommonException expected) {
        }
    }

    @Test
    public void testObjectInputWithChildrenPassesOnBodyMethod() {
        ItemParam parent = param("obj", ParamTypeEnum.OBJECT);
        parent.setChildren(Collections.singletonList(param("field", ParamTypeEnum.STRING)));
        parent.checkValid(HttpMethodEnum.POST);
        assertEquals(1, parent.getChildren().size());
    }

    @Test
    public void testNonObjectInputResetsChildrenToEmpty() {
        ItemParam plain = param("plain", ParamTypeEnum.STRING);
        plain.setChildren(null);
        plain.checkValid(HttpMethodEnum.GET);
        assertNotNull(plain.getChildren());
        assertTrue(plain.getChildren().isEmpty());
    }

    @Test
    public void testObjectInputWithEmptyChildrenListRejected() {
        // present-but-empty children list is as useless as no children at all
        ItemParam parent = param("obj", ParamTypeEnum.OBJECT);
        parent.setChildren(new java.util.ArrayList<>());
        try {
            parent.checkValid(HttpMethodEnum.POST);
            fail("empty children list must be rejected for object params");
        } catch (CommonException expected) {
            assertTrue(expected.getMessage().contains("child parameter"));
        }
    }

    @Test
    public void testIsEnumStaysOutOfTheJsonWhileNull() {
        // interface parameters share this class: their stored params JSON, version snapshots and
        // export files must not gain an "isEnum": null entry (JsonUtils is the serializer the
        // params column goes through)
        String plain = com.cs.persistence.util.JsonUtils.toJsonString(param("p", ParamTypeEnum.STRING));
        assertFalse(plain, plain.contains("isEnum"));

        ItemParam marked = param("dt", ParamTypeEnum.STRING);
        marked.setIsEnum(Boolean.TRUE);
        ItemParam roundTrip = com.cs.persistence.util.JsonUtils.toBeanList(
                com.cs.persistence.util.JsonUtils.toJsonString(Collections.singletonList(marked)),
                ItemParam.class).get(0);
        assertEquals(Boolean.TRUE, roundTrip.getIsEnum());

        // an explicit null still reads back as null
        ItemParam explicit = com.cs.persistence.util.JsonUtils.toBeanObject(
                "{\"name\":\"p\",\"isEnum\":null}", ItemParam.class);
        assertNull(explicit.getIsEnum());
    }
}
