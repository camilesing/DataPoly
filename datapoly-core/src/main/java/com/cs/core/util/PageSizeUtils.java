// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import cn.hutool.core.util.NumberUtil;
import cn.hutool.extra.spring.SpringUtil;
import com.cs.common.consts.Constants;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.persistence.util.PageUtils;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.env.Environment;

import java.util.Map;

@Slf4j
@UtilityClass
public class PageSizeUtils {

    /**
     * Implicit pagination fallback switch (H4): off by default — queries without declared/passed pagination parameters are no longer silently LIMIT-truncated;
     * set true to restore the old "every query defaults to LIMIT 10" behavior.
     */
    private static final String IMPLICIT_PAGINATION_KEY = "datapoly.executor.pagination.implicit-enabled";

    public static int getPageFromParams(Map<String, Object> params) {
        int page = (null == params.get(Constants.PARAM_PAGE_NUMBER))
                ? 1
                : NumberUtil.parseInt(params.get(Constants.PARAM_PAGE_NUMBER).toString());
        if (page <= 0) {
            page = 1;
        }
        return page;
    }

    /**
     * The requested page size, clamped to {@link PageUtils#MAX_PAGE_SIZE} — the same bound the
     * management console's lists are held to. A caller could otherwise ask for two billion rows per
     * page and turn every paged API into a full-table pull; the bound is silent on purpose (the
     * caller gets a full last page, {@code total} is unaffected).
     */
    public static int getSizeFromParams(Map<String, Object> params) {
        int size = (null == params.get(Constants.PARAM_PAGE_SIZE))
                ? 10
                : NumberUtil.parseInt(params.get(Constants.PARAM_PAGE_SIZE).toString());
        if (size <= 0) {
            size = 10;
        }
        return Math.min(size, PageUtils.MAX_PAGE_SIZE);
    }

    /**
     * Guards the paging arithmetic: every dialect's page consumer computes {@code (page - 1) * size} in
     * int, and the row-number dialects (Oracle, DB2, Sybase) also the upper bound {@code page * size},
     * so an oversized page/size (apiPageSize=2000000000 with page=2) wrapped around to a negative OFFSET
     * or bound and surfaced as a driver SQL error or an empty page. Both products must fit an int; the
     * first one alone never trips for page=2, the second one is what does. {@link #getSizeFromParams}
     * already bounds the size; this stays for the page number and for a consumer that builds its own
     * size. Call it right before a page consumer runs.
     */
    public static void checkPageOffset(int page, int size) {
        if ((long) (page - 1) * size > Integer.MAX_VALUE || (long) page * size > Integer.MAX_VALUE) {
            throw new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT, "api.page.out.of.range");
        }
    }

    /**
     * Whether this is a paginated request (H4): pagination applies when either apiPageNum/apiPageSize has a non-empty value.
     * Pagination is declaration-driven — mergeParameters materializes declared default values into the parameter map, so APIs that declare pagination parameters behave unchanged;
     * judge by value rather than containsKey so a declared-but-empty parameter is not mistaken for pagination.
     */
    public static boolean isPagingRequest(Map<String, Object> params) {
        return null != params.get(Constants.PARAM_PAGE_NUMBER) || null != params.get(Constants.PARAM_PAGE_SIZE);
    }

    /**
     * Whether to append LIMIT/OFFSET (H4): paginated request, or implicit pagination fallback switch enabled.
     * SqlExecutorService is not a Spring bean; switches are read lazily from the Environment (same pattern as ScriptSandboxConfiguration).
     */
    public static boolean shouldAppendPagination(Map<String, Object> params) {
        return isPagingRequest(params) || isImplicitPaginationEnabled();
    }

    private static boolean isImplicitPaginationEnabled() {
        try {
            Environment environment = SpringUtil.getBean(Environment.class);
            String value = environment.getProperty(IMPLICIT_PAGINATION_KEY);
            return Boolean.parseBoolean(StringUtils.trimToEmpty(value));
        } catch (Exception e) {
            return false;
        }
    }

}
