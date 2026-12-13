// Use of this source code is governed by a BSD-style license
package com.cs.persistence;

/** The meta-store contract on MySQL 8.0. */
public class MetaStoreMySqlTest extends MetaStoreContractTest {

    @Override
    protected MetaStore.Dialect dialect() {
        return MetaStore.Dialect.MYSQL;
    }
}
