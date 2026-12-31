// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence;

/** The meta-store contract on PostgreSQL 14. */
public class MetaStorePostgresTest extends MetaStoreContractTest {

    @Override
    protected MetaStore.Dialect dialect() {
        return MetaStore.Dialect.POSTGRES;
    }
}
