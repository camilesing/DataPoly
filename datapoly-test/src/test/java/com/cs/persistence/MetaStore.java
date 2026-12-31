// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.cs.persistence.config.MybatisDatabaseConfiguration;
import com.cs.testing.HutoolSpringStub;
import com.cs.testing.HutoolSpringStub.Registration;
import com.github.pagehelper.PageInterceptor;
import jakarta.annotation.Resource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.integration.spring.SpringResourceAccessor;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.stereotype.Repository;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.util.ClassUtils;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * One real meta-store, migrated and wired the way the manager wires it at startup: the Liquibase
 * changelog of the engine (same changelog table names), then every mapper of
 * {@code com.cs.persistence.mapper} on a MyBatis-Plus factory with the application's databaseId
 * provider and the PageHelper interceptor, then every DAO of {@code com.cs.persistence.dao} with
 * its {@code @Resource} fields and a real transaction advisor — so {@code @Transactional},
 * {@code REQUIRES_NEW} and rollback behave as they do in the running service.
 *
 * <p>Each test class gets a database of its own on the shared container; the changelog is applied
 * once per database, exactly like a first manager start.</p>
 */
final class MetaStore implements AutoCloseable {

    /** The manager's own changelog bookkeeping tables (application.yaml, spring.liquibase.*). */
    private static final String CHANGE_LOG_TABLE = "DATAPOLY_DB_CHANGE_LOG_RECORD";
    private static final String CHANGE_LOG_LOCK_TABLE = "DATAPOLY_DB_CHANGE_LOG_LOCK";

    enum Dialect {
        MYSQL, POSTGRES
    }

    final Dialect dialect;
    final DataSource dataSource;
    final SqlSessionTemplate sqlSession;
    /** How many changeSets the changelog holds — all of them applied by {@link #migrate}. */
    int changeSets;
    private final List<Class<?>> mappers = new java.util.ArrayList<>();
    private final Map<Class<?>, Object> daos = new HashMap<>();
    /** What {@link #installSpringUtil()} registered; {@link #close()} puts the previous registry value back. */
    private Registration springUtil;

    private MetaStore(Dialect dialect, DataSource dataSource) throws Exception {
        this.dialect = dialect;
        this.dataSource = dataSource;
        this.sqlSession = buildSqlSession(dataSource, mappers);
        wireDaos(new DataSourceTransactionManager(dataSource));
        // VersionCommitDao resolves itself through SpringUtil to reach its own transactional proxy
        springUtil = installSpringUtil();
    }

    static MetaStore migrate(Dialect dialect, String databaseName) throws Exception {
        JdbcDatabaseContainer<?> container = container(dialect);
        String host = container.getHost();
        String user = container.getUsername();
        String password = container.getPassword();
        String adminUrl;
        String adminUser;
        String adminPassword;
        String url;
        if (Dialect.MYSQL == dialect) {
            int port = ((MySQLContainer<?>) container).getMappedPort(MySQLContainer.MYSQL_PORT);
            // the application URL flags, minus the ones a deployment decides (serverTimezone, allowMultiQueries)
            url = "jdbc:mysql://" + host + ":" + port + "/" + databaseName
                    + "?useUnicode=true&characterEncoding=UTF-8&useSSL=false&allowPublicKeyRetrieval=true"
                    + "&serverTimezone=Asia/Shanghai";
            adminUrl = "jdbc:mysql://" + host + ":" + port + "/mysql?useSSL=false&allowPublicKeyRetrieval=true";
            // root for the store itself as well: the image's application user may only touch its own database
            adminUser = MetaStoreDatabase.MYSQL_ROOT_USER;
            adminPassword = password;
            user = adminUser;
        } else {
            int port = container.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT);
            url = "jdbc:postgresql://" + host + ":" + port + "/" + databaseName;
            // the container user is the cluster superuser: it may create the per-class databases
            adminUrl = "jdbc:postgresql://" + host + ":" + port + "/postgres";
            adminUser = user;
            adminPassword = password;
        }
        try (Connection admin = DriverManager.getConnection(adminUrl, adminUser, adminPassword);
             Statement statement = admin.createStatement()) {
            statement.execute(Dialect.MYSQL == dialect
                    ? "DROP DATABASE IF EXISTS `" + databaseName + "`"
                    : "DROP DATABASE IF EXISTS " + databaseName);
            statement.execute(Dialect.MYSQL == dialect
                    ? "CREATE DATABASE `" + databaseName + "`"
                    : "CREATE DATABASE " + databaseName);
        }
        MetaStore metaStore = new MetaStore(dialect, new DriverManagerDataSource(url, user, password));
        metaStore.changeSets = metaStore.runChangelog();
        return metaStore;
    }

    private static JdbcDatabaseContainer<?> container(Dialect dialect) {
        return Dialect.MYSQL == dialect ? MetaStoreDatabase.mysql() : MetaStoreDatabase.postgres();
    }

    /** Applies the changelog the manager applies at startup; returns how many changeSets it holds. */
    int runChangelog() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try {
                database.setDatabaseChangeLogTableName(CHANGE_LOG_TABLE);
                database.setDatabaseChangeLogLockTableName(CHANGE_LOG_LOCK_TABLE);
                Liquibase liquibase = new Liquibase(changeLog(), changelogResourceAccessor(), database);
                liquibase.update(new Contexts(), new LabelExpression());
                return liquibase.getDatabaseChangeLog().getChangeSets().size();
            } finally {
                database.close();
            }
        }
    }

    /** What a second manager start would still run: nothing on an up-to-date database. */
    int pendingChangeSets() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try {
                database.setDatabaseChangeLogTableName(CHANGE_LOG_TABLE);
                database.setDatabaseChangeLogLockTableName(CHANGE_LOG_LOCK_TABLE);
                Liquibase liquibase = new Liquibase(changeLog(), changelogResourceAccessor(), database);
                return liquibase.listUnrunChangeSets(new Contexts(), new LabelExpression()).size();
            } finally {
                database.close();
            }
        }
    }

    String changeLog() {
        return Dialect.MYSQL == dialect
                ? "classpath:db/changelog/db.changelog-master.yaml"
                : "classpath:pg/changelog/db.changelog-master.yaml";
    }

    @SuppressWarnings("unchecked")
    <T> T mapper(Class<T> mapperType) {
        return (T) sqlSession.getMapper(mapperType);
    }

    /** The mapper interfaces carrying hand-written SQL — what {@code everyAnnotationStatement…} drives. */
    List<Class<?>> mappers() {
        return mappers;
    }

    @SuppressWarnings("unchecked")
    <T> T dao(Class<T> daoType) {
        return (T) daos.get(daoType);
    }

    /**
     * Every {@code @Repository} of the DAO package: a target with its {@code @Resource} fields set, wrapped
     * in the transaction advisor the application gives it. Targets are all created before any field is
     * wired because DAOs reference each other (ApiAssignmentDao → ApiContextDao).
     */
    private void wireDaos(PlatformTransactionManager transactionManager) throws Exception {
        Map<Class<?>, Object> targets = new LinkedHashMap<>();
        for (Class<?> type : scan("com.cs.persistence.dao", false)) {
            if (type.isAnnotationPresent(Repository.class)) {
                targets.put(type, type.getDeclaredConstructor().newInstance());
            }
        }
        for (Map.Entry<Class<?>, Object> entry : targets.entrySet()) {
            ProxyFactory proxyFactory = new ProxyFactory(entry.getValue());
            proxyFactory.setProxyTargetClass(true);
            TransactionInterceptor interceptor = new TransactionInterceptor();
            interceptor.setTransactionManager(transactionManager);
            interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
            proxyFactory.addAdvice(interceptor);
            daos.put(entry.getKey(), proxyFactory.getProxy());
        }
        for (Map.Entry<Class<?>, Object> entry : targets.entrySet()) {
            for (Class<?> cursor = entry.getKey(); null != cursor && cursor != Object.class;
                 cursor = cursor.getSuperclass()) {
                for (Field field : cursor.getDeclaredFields()) {
                    if (null == field.getAnnotation(Resource.class)) {
                        continue;
                    }
                    field.setAccessible(true);
                    field.set(entry.getValue(), field.getType().isInterface()
                            ? sqlSession.getMapper(field.getType())
                            : daos.get(field.getType()));
                }
            }
        }
    }

    private Registration installSpringUtil() {
        Object beanFactory = Proxy.newProxyInstance(MetaStore.class.getClassLoader(),
                new Class<?>[]{ConfigurableListableBeanFactory.class}, (proxy, method, args) -> {
                    if ("getBean".equals(method.getName()) && null != args && 1 == args.length
                            && args[0] instanceof Class) {
                        Class<?> wanted = (Class<?>) args[0];
                        if (!wanted.isInterface()) {
                            return dao(wanted);
                        }
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == args[0];
                    }
                    return "toString".equals(method.getName()) ? "metaStoreBeanFactory" : null;
                });
        return HutoolSpringStub.installBeanFactory(beanFactory);
    }

    @Override
    public void close() throws Exception {
        springUtil.close();
    }

    /**
     * The resource accessor the manager itself runs Liquibase with (SpringLiquibase resolves the changelog
     * through Spring's ResourceLoader): the changelogs live in the manager module's resources, reached
     * through this test's own class loader.
     */
    private static SpringResourceAccessor changelogResourceAccessor() {
        return new SpringResourceAccessor(new DefaultResourceLoader(MetaStore.class.getClassLoader()));
    }

    private static SqlSessionTemplate buildSqlSession(DataSource dataSource, List<Class<?>> mappers)
            throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        // application.yaml: mybatis.configuration.map-underscore-to-camel-case
        configuration.setMapUnderscoreToCamelCase(true);
        GlobalConfig globalConfig = GlobalConfigUtils.defaults();
        // application.yaml: mybatis-plus.global-config.banner (the box is only noise in a build log)
        globalConfig.setBanner(false);

        // PageHelper's interceptor with its defaults: PageUtils paginates through PageHelper.startPage
        PageInterceptor pageInterceptor = new PageInterceptor();
        pageInterceptor.setProperties(new java.util.Properties());

        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        factoryBean.setGlobalConfig(globalConfig);
        // the application's databaseId provider: "mysql" / "postgresql" select the dialect branches
        factoryBean.setDatabaseIdProvider(new MybatisDatabaseConfiguration().getDatabaseIdProvider());
        factoryBean.setPlugins(pageInterceptor);
        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        for (Class<?> mapper : scan("com.cs.persistence.mapper", true)) {
            sqlSessionFactory.getConfiguration().addMapper(mapper);
            mappers.add(mapper);
        }
        return new SqlSessionTemplate(sqlSessionFactory);
    }

    /** Every type of the package: the mapper interfaces, or the concrete DAO classes. */
    private static Set<Class<?>> scan(String basePackage, boolean interfaces) {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false) {
                    @Override
                    protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                        return interfaces == beanDefinition.getMetadata().isInterface()
                                && beanDefinition.getMetadata().isIndependent();
                    }
                };
        scanner.addIncludeFilter((MetadataReader metadataReader,
                                  MetadataReaderFactory metadataReaderFactory) -> true);
        Set<Class<?>> types = new TreeSet<>((a, b) -> a.getName().compareTo(b.getName()));
        for (org.springframework.beans.factory.config.BeanDefinition definition
                : scanner.findCandidateComponents(basePackage)) {
            types.add(ClassUtils.resolveClassName(definition.getBeanClassName(),
                    MetaStore.class.getClassLoader()));
        }
        return types;
    }
}
