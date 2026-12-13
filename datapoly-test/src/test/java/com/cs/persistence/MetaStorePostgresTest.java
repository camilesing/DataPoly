// Use of this source code is governed by a BSD-style license
package com.cs.persistence;

/** The meta-store contract on PostgreSQL 14. */
public class MetaStorePostgresTest extends MetaStoreContractTest {

    @Override
    protected MetaStore.Dialect dialect() {
        return MetaStore.Dialect.POSTGRES;
    }
}
