// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing.fixtures;

import com.cs.common.enums.ProductTypeEnum;
import com.cs.persistence.entity.DataSourceEntity;

/**
 * Data source rows of the shapes the tests give the services: typed as the product the engine is
 * asked for, pointing at the JDBC URL the test actually has.
 */
public final class DataSources {

    private static final String H2_DRIVER = "org.h2.Driver";

    private DataSources() {
    }

    /** A row of every field, exactly as given. */
    public static DataSourceEntity of(long id, String name, ProductTypeEnum type, String version, String driver,
                                      String url, String username, String password) {
        return DataSourceEntity.builder().id(id).name(name).type(type).version(version).driver(driver)
                .url(url).username(username).password(password).build();
    }

    /** A MySQL-typed row that runs on H2's driver with version {@code "test"}: the engines' stand-in for a database. */
    public static DataSourceEntity h2(long id, String name, String url) {
        return h2(id, name, "test", url);
    }

    /** The same with the driver version the row declares. */
    public static DataSourceEntity h2(long id, String name, String version, String url) {
        return of(id, name, ProductTypeEnum.MYSQL, version, H2_DRIVER, url, "sa", "");
    }
}
