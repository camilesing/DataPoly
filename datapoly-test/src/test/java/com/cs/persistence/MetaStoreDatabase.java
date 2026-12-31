// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence;

import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Real meta-store engines behind the integration contract ({@link MetaStoreContractTest}): one
 * container per engine per test JVM, started lazily and shared by every test class that asks.
 *
 * <p>The default {@code mvn test} therefore costs nothing on a machine without Docker — the
 * contract is skipped there — while CI, which has Docker, runs it: the annotation SQL of every
 * mapper, the Liquibase changelogs and the MyBatis-Plus mapping are then exercised on the two
 * databases the product actually ships for instead of on fakes.</p>
 */
public final class MetaStoreDatabase {

    /** MySQL 8.0: the engine the compose file targets for the next version; Connector/J 8.4 drives it. */
    public static final String MYSQL_IMAGE = "mysql:8.0";

    static final String MYSQL_USER = "metastore";
    static final String MYSQL_PASSWORD = "metastore";

    /**
     * Root of the MySQL container, for creating one database per test class (the application user only owns
     * its own database): the image gives root the same password as that user.
     */
    public static final String MYSQL_ROOT_USER = "root";

    public static final String POSTGRES_IMAGE = "postgres:14";

    static final String POSTGRES_USER = "metastore";
    static final String POSTGRES_PASSWORD = "metastore";

    private static volatile MySQLContainer<?> mysql;
    private static volatile PostgreSQLContainer<?> postgres;

    private MetaStoreDatabase() {
    }

    /** Whether a Docker daemon answers; the contract is skipped rather than failed when it does not. */
    public static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable t) {
            return false;
        }
    }

    public static synchronized JdbcDatabaseContainer<?> mysql() {
        if (null == mysql) {
            MySQLContainer<?> container = new MySQLContainer<>(MYSQL_IMAGE)
                    .withDatabaseName("metastore")
                    .withUsername(MYSQL_USER)
                    .withPassword(MYSQL_PASSWORD)
                    // the compose deployment starts MySQL with --default-time-zone=+08:00 (matching the
                    // container TZ and the JDBC serverTimezone); a UTC server would disagree with the
                    // application clock about NOW()/CURDATE() and the stored TIMESTAMP values
                    .withCommand("mysqld", "--default-time-zone=+08:00");
            container.start();
            mysql = container;
        }
        return mysql;
    }

    public static synchronized JdbcDatabaseContainer<?> postgres() {
        if (null == postgres) {
            PostgreSQLContainer<?> container = new PostgreSQLContainer<>(POSTGRES_IMAGE)
                    .withDatabaseName("metastore")
                    .withUsername(POSTGRES_USER)
                    .withPassword(POSTGRES_PASSWORD)
                    // same alignment as the devcontainer PostgreSQL: timezone=Asia/Shanghai
                    .withEnv("TZ", "Asia/Shanghai");
            container.start();
            postgres = container;
        }
        return postgres;
    }
}
