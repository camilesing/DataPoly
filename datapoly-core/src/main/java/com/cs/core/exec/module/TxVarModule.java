// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.common.service.VarModuleInterface;
import com.cs.core.exec.annotation.*;
import com.cs.core.exec.annotation.Module;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.*;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Transaction handle for scripts ({@code db.beginTx()}). The constructor opens a pooled
 * connection; a script that returns or throws without commit/rollback would hold it forever
 * (and the thread-bound {@code TransactionSynchronizationManager} state would leak into the
 * next script on the same pool thread). Every instance therefore registers itself in a
 * thread-local registry and {@link ScriptExecutorService} rolls back the leftovers on the
 * script thread right after evaluation — rollback must run on the owning thread.
 */
@Slf4j
@Module(TxVarModule.VAR_NAME)
public class TxVarModule implements VarModuleInterface {

    protected static final String VAR_NAME = "tx";

    /** What {@code db.beginTx()} opens without options: the same two values it always had. */
    static final int DEFAULT_ISOLATION = TransactionDefinition.ISOLATION_READ_COMMITTED;
    static final int DEFAULT_PROPAGATION = TransactionDefinition.PROPAGATION_REQUIRED;

    private static final String OPTION_ISOLATION = "isolation";
    private static final String OPTION_PROPAGATION = "propagation";
    private static final String OPTION_READ_ONLY = "readOnly";

    private static final ThreadLocal<List<TxVarModule>> OPEN_ON_THREAD = new ThreadLocal<>();

    private final TransactionDefinition transactionDefinition;
    private final PlatformTransactionManager transactionManager;
    private final TransactionStatus transactionStatus;

    public TxVarModule(DataSource dataSource) {
        this(dataSource, definitionOf(null));
    }

    /** Opens a transaction under the given definition: the one {@code db.beginTx(options)} asked for. */
    public TxVarModule(DataSource dataSource, TransactionDefinition transactionDefinition) {
        this.transactionDefinition = transactionDefinition;
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        // NESTED propagation: the savepoint of a transaction that already participates
        manager.setNestedTransactionAllowed(true);
        this.transactionManager = manager;
        this.transactionStatus = this.transactionManager.getTransaction(this.transactionDefinition);
        registry().add(this);
    }

    private static List<TxVarModule> registry() {
        List<TxVarModule> open = OPEN_ON_THREAD.get();
        if (null == open) {
            open = new ArrayList<>();
            OPEN_ON_THREAD.set(open);
        }
        return open;
    }

    /**
     * Rolls back every transaction still open on the current thread and clears the registry.
     * Called by the script executor on the script thread after each evaluation.
     */
    public static void rollbackLeftoversOnCurrentThread() {
        List<TxVarModule> open = OPEN_ON_THREAD.get();
        if (null == open) {
            return;
        }
        OPEN_ON_THREAD.remove();
        for (TxVarModule tx : open) {
            if (!tx.transactionStatus.isCompleted()) {
                try {
                    tx.transactionManager.rollback(tx.transactionStatus);
                    log.warn("Script left an open transaction, rolled back on cleanup");
                } catch (TransactionException e) {
                    log.error("Failed to roll back abandoned script transaction: {}", e.getMessage(), e);
                }
            }
        }
    }

    /**
     * The definition the options of {@code db.beginTx(Map)} name, on top of the defaults above:
     * <ul>
     *   <li>{@code isolation} — READ_UNCOMMITTED / READ_COMMITTED / REPEATABLE_READ / SERIALIZABLE, or DEFAULT for
     *   the datasource's own level; the {@code ISOLATION_} prefix of the Spring constant is optional;</li>
 *   <li>{@code propagation} — REQUIRED / SUPPORTS / MANDATORY / REQUIRES_NEW / NOT_SUPPORTED / NEVER / NESTED,
     *   the {@code PROPAGATION_} prefix optional;</li>
     *   <li>{@code readOnly} — true or false: the transaction's connection is set read-only, and the database enforces
     *   it (MySQL and PostgreSQL refuse a write in such a transaction; Spring's JdbcTemplate itself no longer does).</li>
     * </ul>
     * Names are case-insensitive and every option is optional; a null value leaves the default. Anything else — an
     * unknown key, a value that is not one of these names — is an {@code ERROR_INVALID_ARGUMENT}: a typo in an option
     * must not open a transaction with a level nobody asked for. Nothing is opened here: the caller opens.
     */
    static TransactionDefinition definitionOf(Map<?, ?> options) {
        DefaultTransactionDefinition definition = new DefaultTransactionDefinition();
        definition.setIsolationLevel(DEFAULT_ISOLATION);
        definition.setPropagationBehavior(DEFAULT_PROPAGATION);
        if (null == options) {
            return definition;
        }
        for (Map.Entry<?, ?> option : options.entrySet()) {
            String key = String.valueOf(option.getKey());
            Object value = option.getValue();
            if (null == value) {
                continue;
            }
            switch (key) {
                case OPTION_ISOLATION:
                    definition.setIsolationLevel(isolationOf(key, value));
                    break;
                case OPTION_PROPAGATION:
                    definition.setPropagationBehavior(propagationOf(key, value));
                    break;
                case OPTION_READ_ONLY:
                    definition.setReadOnly(readOnlyOf(key, value));
                    break;
                default:
                    throw invalid("db.beginTx: unknown option [" + key
                            + "], expected isolation / propagation / readOnly");
            }
        }
        return definition;
    }

    private static int isolationOf(String key, Object value) {
        String name = constantName(value, "ISOLATION_");
        switch (name) {
            case "DEFAULT":
                return TransactionDefinition.ISOLATION_DEFAULT;
            case "READ_UNCOMMITTED":
                return TransactionDefinition.ISOLATION_READ_UNCOMMITTED;
            case "READ_COMMITTED":
                return TransactionDefinition.ISOLATION_READ_COMMITTED;
            case "REPEATABLE_READ":
                return TransactionDefinition.ISOLATION_REPEATABLE_READ;
            case "SERIALIZABLE":
                return TransactionDefinition.ISOLATION_SERIALIZABLE;
            default:
                throw invalid("db.beginTx: " + key + " must be READ_UNCOMMITTED / READ_COMMITTED / REPEATABLE_READ /"
                        + " SERIALIZABLE / DEFAULT, not [" + value + "]");
        }
    }

    private static int propagationOf(String key, Object value) {
        String name = constantName(value, "PROPAGATION_");
        switch (name) {
            case "REQUIRED":
                return TransactionDefinition.PROPAGATION_REQUIRED;
            case "SUPPORTS":
                return TransactionDefinition.PROPAGATION_SUPPORTS;
            case "MANDATORY":
                return TransactionDefinition.PROPAGATION_MANDATORY;
            case "REQUIRES_NEW":
                return TransactionDefinition.PROPAGATION_REQUIRES_NEW;
            case "NOT_SUPPORTED":
                return TransactionDefinition.PROPAGATION_NOT_SUPPORTED;
            case "NEVER":
                return TransactionDefinition.PROPAGATION_NEVER;
            case "NESTED":
                return TransactionDefinition.PROPAGATION_NESTED;
            default:
                throw invalid("db.beginTx: " + key + " must be REQUIRED / SUPPORTS / MANDATORY / REQUIRES_NEW /"
                        + " NOT_SUPPORTED / NEVER / NESTED, not [" + value + "]");
        }
    }

    private static boolean readOnlyOf(String key, Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        if (value instanceof String) {
            String text = ((String) value).trim().toLowerCase(Locale.ROOT);
            if ("true".equals(text)) {
                return true;
            }
            if ("false".equals(text)) {
                return false;
            }
        }
        throw invalid("db.beginTx: " + key + " must be true or false, not [" + value + "]");
    }

    /** The option value as the bare name of the Spring constant it names: upper case, the constant's prefix off. */
    private static String constantName(Object value, String prefix) {
        String name = String.valueOf(value).trim().toUpperCase(Locale.ROOT);
        return name.startsWith(prefix) ? name.substring(prefix.length()) : name;
    }

    private static CommonException invalid(String message) {
        return new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, message);
    }

    @Override
    public String getVarModuleName() {
        return VAR_NAME;
    }

    @Comment("comment.tx.commit")
    public void commit() {
        this.transactionManager.commit(this.transactionStatus);
    }

    @Comment("comment.tx.rollback")
    public void rollback() {
        this.transactionManager.rollback(this.transactionStatus);
    }
}
