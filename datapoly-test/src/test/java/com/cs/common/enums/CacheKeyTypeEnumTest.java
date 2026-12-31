// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.enums;

import org.junit.Test;

import static org.junit.Assert.*;

public class CacheKeyTypeEnumTest {

    @Test
    public void testCacheFlagAndDescriptions() {
        assertFalse(CacheKeyTypeEnum.NONE.isUseCache());
        assertTrue(CacheKeyTypeEnum.AUTO.isUseCache());
        assertTrue(CacheKeyTypeEnum.SPEL.isUseCache());

        assertEquals("关闭缓存不需要生产缓存KEY", CacheKeyTypeEnum.NONE.getName());
        assertEquals("根据入参自动生成缓存KEY", CacheKeyTypeEnum.AUTO.getName());
        assertEquals("使用SpEL计算生成缓存KEY", CacheKeyTypeEnum.SPEL.getName());
    }
}
