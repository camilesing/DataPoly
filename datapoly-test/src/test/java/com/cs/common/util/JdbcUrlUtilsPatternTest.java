// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.util.regex.Matcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Every URL template {@link JdbcUrlUtils} names a group in, and the sample URL that stands for it:
 * one row per (template, URL) pair, each naming the groups the sample must yield — a group left out
 * of the expectation is one the sample does not carry (null). The two rows that must not match pin
 * what the templates deliberately reject.
 */
@RunWith(Parameterized.class)
public class JdbcUrlUtilsPatternTest {

    private static final String MYSQL_LIKE = "jdbc:mysql://{host}[:{port}]/[{database}][\\?{params}]";

    /** A row: the case's name, the template, the sample URL, and the groups the sample must yield. */
    public JdbcUrlUtilsPatternTest(String name, String template, String url, String[][] expected) {
        this.template = template;
        this.url = url;
        this.expected = expected;
    }

    private final String template;
    private final String url;
    private final String[][] expected;

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] samples() {
        return new Object[][]{
                {"mysql, every segment", MYSQL_LIKE, "jdbc:mysql://localhost:3306/test_demo?useUnicode=true&useSSL=false",
                        groups("host", "localhost", "port", "3306", "database", "test_demo", "params", "useUnicode=true&useSSL=false")},
                {"mysql without the optional segments", MYSQL_LIKE, "jdbc:mysql://dbhost/mysql",
                        groups("host", "dbhost", "port", null, "database", "mysql", "params", null)},
                {"mysql rejects a foreign prefix", MYSQL_LIKE, "jdbc:mariadb://localhost:3306/mysql", REJECTED},
                {"host rejects spaces and colons", "jdbc:mysql://{host}[:{port}]/[{database}]", "jdbc:mysql://bad host:3306/db", REJECTED},
                // the "/" before [database] is mandatory; only the database itself is optional
                {"postgresql without a database", "jdbc:postgresql://{host}[:{port}]/[{database}][\\?{params}]",
                        "jdbc:postgresql://localhost:5432/", groups("host", "localhost", "port", "5432", "database", null)},
                {"oracle sid", "jdbc:oracle:thin:@{host}[:{port}]:{sid}", "jdbc:oracle:thin:@localhost:1521:orcl",
                        groups("host", "localhost", "port", "1521", "sid", "orcl")},
                {"oracle service name", "jdbc:oracle:thin:@//{host}[:{port}]/{name}", "jdbc:oracle:thin:@//localhost:1521/orcl.city.com",
                        groups("host", "localhost", "name", "orcl.city.com")},
                {"sqlserver with params", "jdbc:sqlserver://{host}[:{port}][;DatabaseName={database}][;{params}]",
                        "jdbc:sqlserver://localhost:1433;DatabaseName=中文;user=MyUserName",
                        groups("host", "localhost", "port", "1433", "database", "中文", "params", "user=MyUserName")},
                {"sqlite file", "jdbc:sqlite:{file}", "jdbc:sqlite:/tmp/phone.db", groups("file", "/tmp/phone.db")},
                {"sqlite windows path", "jdbc:sqlite:{file}", "jdbc:sqlite:D:\\Project\\Test\\phone.db",
                        groups("file", "D:\\Project\\Test\\phone.db")},
                {"sqlite resource", "jdbc:sqlite::resource:{file}", "jdbc:sqlite::resource:/tmp/test.db",
                        groups("file", "/tmp/test.db")},
                // {folder} uses the lazy ".+?" regex: characters the default host class rejects stay legal
                {"folder allows spaces", "scheme://{folder}/{file}", "scheme://data dir/phone.db",
                        groups("folder", "data dir", "file", "phone.db")},
                {"teradata with params", "jdbc:teradata://{host}/DATABASE={database},DBS_PORT={port}[,{params}]",
                        "jdbc:teradata://localhost/DATABASE=test,DBS_PORT=1234,CLIENT_CHARSET=EUC_CN",
                        groups("host", "localhost", "database", "test", "port", "1234", "params", "CLIENT_CHARSET=EUC_CN")},
                {"db2 with colon-separated params", "jdbc:db2://{host}:{port}/{database}[:{params}]",
                        "jdbc:db2://localhost:50000/testdb:driverType=4;fullyMaterializeLobData=true",
                        groups("host", "localhost", "port", "50000", "database", "testdb", "params", "driverType=4;fullyMaterializeLobData=true")},
                {"mariadb", "jdbc:mariadb://{host}[:{port}]/[{database}][\\?{params}]", "jdbc:mariadb://localhost:3306/test_demo",
                        groups("host", "localhost", "port", "3306", "database", "test_demo", "params", null)},
                {"kingbase8", "jdbc:kingbase8://{host}[:{port}]/[{database}][\\?{params}]", "jdbc:kingbase8://localhost:54321/sample",
                        groups("host", "localhost", "port", "54321", "database", "sample")},
                {"dameng with database and params", "jdbc:dm://{host}:{port}[/{database}][\\?{params}]",
                        "jdbc:dm://localhost:5236/user?param=hello",
                        groups("host", "localhost", "port", "5236", "database", "user", "params", "param=hello")},
                {"dameng bare host and port", "jdbc:dm://{host}:{port}[/{database}][\\?{params}]", "jdbc:dm://localhost:5236",
                        groups("host", "localhost", "port", "5236", "database", null, "params", null)},
                {"hive2 with semicolon params", "jdbc:hive2://{host}[:{port}]/[{database}][;{params}]",
                        "jdbc:hive2://127.0.0.1:10000/default;a=b;c=d?useUnicode=true",
                        groups("host", "127.0.0.1", "port", "10000", "database", "default", "params", "a=b;c=d?useUnicode=true")},
                {"impala", "jdbc:impala://{host}[:{port}]/[{database}][;{params}]",
                        "jdbc:impala://172.17.2.12:10000/default;escape=false", groups("params", "escape=false")},
                {"mongodb", "jdbc:mongodb://{host}[:{port}]/[{database}][\\?{params}]",
                        "jdbc:mongodb://127.0.0.1:27017/admin?authSource=admin&authMechanism=SCRAM-SHA-1",
                        groups("host", "127.0.0.1", "port", "27017", "database", "admin", "params", "authSource=admin&authMechanism=SCRAM-SHA-1")},
                {"clickhouse", "jdbc:clickhouse://{host}[:{port}]/[{database}][\\?{params}]",
                        "jdbc:clickhouse://127.0.0.1:8123/default", groups("host", "127.0.0.1", "port", "8123", "database", "default")},
                {"opengauss", "jdbc:opengauss://{host}[:{port}]/[{database}][\\?{params}]",
                        "jdbc:opengauss://172.17.2.10:5432/test", groups("database", "test")},
                {"oscar", "jdbc:oscar://{host}[:{port}]/[{database}][\\?{params}]",
                        "jdbc:oscar://172.17.2.10:2003/OSCRDB", groups("database", "OSCRDB")},
                {"gbase", "jdbc:gbase://{host}[:{port}]/[{database}][\\?{params}]",
                        "jdbc:gbase://172.17.2.10:5258/test", groups("port", "5258")},
                {"sybase", "jdbc:sybase:Tds:{host}[:{port}][/{database}][\\?{params}]",
                        "jdbc:sybase:Tds:172.17.2.10:5000/test?charset=cp936",
                        groups("host", "172.17.2.10", "database", "test", "params", "charset=cp936")},
                {"oceanbase", "jdbc:oceanbase://{host}[:{port}]/[{database}][\\?{params}]",
                        "jdbc:oceanbase://127.0.0.1:2881/test", groups("port", "2881")},
                {"tdengine", "jdbc:TAOS-RS://{host}[:{port}]/[{database}][\\?{params}]",
                        "jdbc:TAOS-RS://172.17.2.10:6041/test", groups("host", "172.17.2.10")},
                {"elasticsearch", "jdbc:esdriver://{host}:{port}[\\?{params}]", "jdbc:esdriver://172.17.2.10:9200",
                        groups("port", "9200", "params", null)},
                {"http restful", "jdbc:restful://{host}:{port}[\\?{params}]", "jdbc:restful://172.17.2.10:8080",
                        groups("host", "172.17.2.10", "port", "8080")},
                // the documented HTTP sample embeds "http://" in the host slot, which the default host
                // regex rejects — the service therefore skips pattern validation for the HTTP type
                {"http restful rejects an embedded scheme", "jdbc:restful://{host}:{port}[\\?{params}]",
                        "jdbc:restful://http://172.17.2.10:8080", REJECTED},
                {"odps over http", "jdbc:odps:http://{host}/api[\\?{params}]",
                        "jdbc:odps:http://service.cn-hangzhou.maxcompute.aliyun.com/api?project=demo",
                        groups("host", "service.cn-hangzhou.maxcompute.aliyun.com", "params", "project=demo")},
                {"odps over https", "jdbc:odps:https://{host}/api[\\?{params}]",
                        "jdbc:odps:https://service.cn-hangzhou.maxcompute.aliyun.com/api",
                        groups("host", "service.cn-hangzhou.maxcompute.aliyun.com", "params", null)},
        };
    }

    /** The groups a sample must yield: name, value, name, value, ...; a null value is an absent group. */
    private static String[][] groups(String... namesAndValues) {
        String[][] groups = new String[namesAndValues.length / 2][];
        for (int i = 0; i < groups.length; i++) {
            groups[i] = new String[]{namesAndValues[2 * i], namesAndValues[2 * i + 1]};
        }
        return groups;
    }

    /** The expectation of a sample that must not match at all. */
    private static final String[][] REJECTED = null;

    @Test
    public void sampleYieldsTheNamedGroups() {
        Matcher matcher = JdbcUrlUtils.getPattern(template).matcher(url);
        if (null == expected) {
            assertFalse(url + " must not match " + template, matcher.matches());
            return;
        }
        assertTrue(url + " must match " + template, matcher.matches());
        for (String[] group : expected) {
            assertEquals("group '" + group[0] + "' of " + url, group[1], matcher.group(group[0]));
        }
    }
}
