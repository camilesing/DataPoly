// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.cache;

import java.util.Map;

public interface CacheFactory {

    <T> Map<String, T> getCacheMap(String key, Class<T> clazz);

    DistributedCache getDistributedCache(String name);
}
