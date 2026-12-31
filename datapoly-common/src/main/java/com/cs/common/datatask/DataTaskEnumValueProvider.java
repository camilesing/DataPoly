// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.datatask;

/**
 * SPI for obtaining the candidate values of an export parameter marked as enum.
 *
 * <p>The host owns the lifecycle around acquisition — configuration parsing, the 60-second
 * button throttle, the once-a-minute refresh schedule, persistence into
 * {@code DATAPOLY_DATA_TASK_PARAM_ENUM} and delivery of the values to the run dialog — and
 * delegates only the "give me the values" step here. The built-in provider
 * ({@link #DEFAULT_TYPE}) renders and executes a {@code SELECT DISTINCT} against the
 * configured datasource; a future implementation may instead ask a remote metadata service
 * and never open a SQL connection.</p>
 *
 * <p>Providers are discovered like {@link DataTaskSink}s: Spring beans first, then
 * {@code META-INF/services/com.cs.common.datatask.DataTaskEnumValueProvider}. A non-default
 * provider that {@link #supports} a request is preferred over the built-in one, so an
 * extension jar can take over for its own datasource type without touching host code.
 * Exactly one may: two providers supporting the same request is refused rather than settled
 * by registration order, so an implementation must claim only what is its own.</p>
 */
public interface DataTaskEnumValueProvider {

    /** Registration key of the built-in JDBC/SQL provider; always present in the core. */
    String DEFAULT_TYPE = "sql";

    /** Registration key, unique among providers of one deployment. */
    String type();

    /**
     * Whether this provider wants to serve the request. Called for non-default providers only;
     * the built-in SQL provider is the fallback and need not claim anything.
     */
    default boolean supports(DataTaskEnumFetchRequest request) {
        return true;
    }

    /**
     * Cheap, side-effect-free validation run when an export definition is saved. Must not open
     * a connection: malformed configuration is rejected here, unreachable sources are not.
     */
    default void validate(DataTaskEnumFetchRequest request) {
    }

    /**
     * Identity used by the manual refresh button's once-per-minute throttle. The built-in
     * provider reports datasource + schema/table so two parameters of the same table share one
     * window; a remote provider can report whatever source unit it loads.
     */
    default String sourceKey(DataTaskEnumFetchRequest request) {
        return request.getDatasourceId() + "|" + request.getParamName();
    }

    /** Fetch up to {@code request.getMaxValues()} distinct values, in source order. */
    DataTaskEnumFetchResult fetch(DataTaskEnumFetchRequest request);
}