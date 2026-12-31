// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing.fixtures;

/**
 * The in-memory H2 databases the engine tests run against: MySQL mode so the engines' MySQL dialect
 * applies, identifiers folded to lower case so column labels match the camel-cased field names
 * (H2's default folds them to upper case), kept alive for the rest of the JVM.
 */
public final class H2TestDatabase {

    private H2TestDatabase() {
    }

    /** The JDBC URL of the scratch database {@code name}; the same name shares one database. */
    public static String scratchDb(String name) {
        return "jdbc:h2:mem:" + name + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    }
}
