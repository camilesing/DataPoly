// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.service;

import com.cs.common.enums.ParamTypeEnum;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.persistence.dao.SystemParamDao;
import com.cs.persistence.entity.SystemParamEntity;
import com.cs.testing.MapperRecorder;
import org.junit.Before;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

public class SystemParamServiceTest {

    private MapperRecorder recorder;
    private SystemParamService service;

    private SystemParamEntity param(ParamTypeEnum type, String value) {
        return SystemParamEntity.builder().paramType(type).paramValue(value).build();
    }

    @Before
    public void setUp() {
        recorder = new MapperRecorder();
        SystemParamDao systemParamDao = new SystemParamDao();
        DataTaskTestSupport.setField(systemParamDao, "systemParamMapper",
                recorder.create(com.cs.persistence.mapper.SystemParamMapper.class));
        service = new SystemParamService();
        DataTaskTestSupport.setField(service, "systemParamDao", systemParamDao);
    }

    @Test
    public void testGetByParamKeyConvertsValue() {
        recorder.stub("selectOne", param(ParamTypeEnum.LONG, "42"), param(ParamTypeEnum.BOOLEAN, "true"));
        assertEquals(Long.valueOf(42L), service.getByParamKey("k1"));
        assertEquals(Boolean.TRUE, service.getByParamKey("k2"));
    }

    @Test
    public void testGetByParamKeyMissingThrows() {
        recorder.stub("selectOne", (Object) null);
        DataTaskTestSupport.assertThrows(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                () -> service.getByParamKey("missing"));
    }

    @Test
    public void testUpdateByParamKeyConvertsAndPersists() {
        // service lookup resolves via selectOne; the dao itself no longer re-reads the row
        recorder.stub("selectOne", param(ParamTypeEnum.BOOLEAN, "false"));
        service.updateByParamKey("k", "true");
        assertEquals(1, recorder.count("update"));
        Object[] call = recorder.calls("update").get(0);
        assertNull("conditional update carries no entity payload", call[0]);
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<?> wrapper =
                (com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<?>) call[1];
        // the where segment renders lazily: render it first so its params land in the map
        String customSql = wrapper.getCustomSqlSegment();
        assertTrue("param_value must be set",
                wrapper.getSqlSet().contains("param_value"));
        assertTrue("row must be selected by param_key",
                customSql.contains("param_key"));
        assertTrue("converted value must be bound",
                wrapper.getParamNameValuePairs().containsValue("true"));
        assertTrue("row key must be bound",
                wrapper.getParamNameValuePairs().containsValue("k"));
    }

    @Test
    public void testUpdateByParamKeyRejectsBlankConvertibleValue() {
        recorder.stub("selectOne", param(ParamTypeEnum.LONG, "1"), (Object) null);
        // a blank value converts to null: an invalid value, not a missing row
        DataTaskTestSupport.assertThrows(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                () -> service.updateByParamKey("k", " "));
        DataTaskTestSupport.assertThrows(ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS,
                () -> service.updateByParamKey("k", "1"));
        assertEquals(0, recorder.count("update"));
    }

    @Test
    public void testGetIntByParamKeyDefaults() {
        recorder.stub("selectOne", (Object) null, param(ParamTypeEnum.LONG, "9"),
                param(ParamTypeEnum.LONG, "not-a-number"), param(ParamTypeEnum.STRING, "9"));
        assertEquals(7, service.getIntByParamKey("missing", 7).intValue());
        assertEquals(9, service.getIntByParamKey("k", 7).intValue());
        assertEquals("unparsable value falls back to default", 7, service.getIntByParamKey("k", 7).intValue());
        assertEquals("non-LONG typed params fall back to default", 7, service.getIntByParamKey("k", 7).intValue());
    }
}
