// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.util;

import com.cs.common.consts.Constants;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import org.junit.*;

import java.util.*;

/**
 * Pagination semantics test (H4): queries without declared/passed pagination parameters are no longer silently LIMIT-truncated;
 * requests that pass apiPageNum/apiPageSize (or declare defaults) are still paginated.
 */
public class PageSizeUtilsTest {

    @Test
    public void pagingRequestWithoutPageParams() {
        Map<String, Object> params = new HashMap<>();
        params.put("userName", "tom");
        Assert.assertFalse(PageSizeUtils.isPagingRequest(params));
    }

    @Test
    public void pagingRequestWithPageNumber() {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_PAGE_NUMBER, 2);
        Assert.assertTrue(PageSizeUtils.isPagingRequest(params));
    }

    @Test
    public void pagingRequestWithPageSizeOnly() {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_PAGE_SIZE, "20");
        Assert.assertTrue(PageSizeUtils.isPagingRequest(params));
    }

    @Test
    public void pagingRequestWithNullValueParams() {
        // A declared parameter with an empty value (not passed and no default) does not count as a paginated request
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_PAGE_NUMBER, null);
        params.put(Constants.PARAM_PAGE_SIZE, null);
        Assert.assertFalse(PageSizeUtils.isPagingRequest(params));
    }

    @Test
    public void shouldNotAppendPaginationByDefault() {
        // No pagination parameters and the implicit pagination switch unconfigured (default off, false fallback without Spring): no pagination appended
        Map<String, Object> params = new HashMap<>();
        Assert.assertFalse(PageSizeUtils.shouldAppendPagination(params));
    }

    @Test
    public void shouldAppendPaginationForPagingRequest() {
        Map<String, Object> params = new HashMap<>();
        params.put(Constants.PARAM_PAGE_SIZE, 20);
        Assert.assertTrue(PageSizeUtils.shouldAppendPagination(params));
    }

    @Test
    public void offsetOverflowIsRejectedWithoutCappingThePageSize() {
        // any size on the first page is fine: the guard bounds the page window, not the size itself
        PageSizeUtils.checkPageOffset(1, Integer.MAX_VALUE);
        // half the int range per page: the second page still ends exactly at Integer.MAX_VALUE
        PageSizeUtils.checkPageOffset(2, 1073741823);

        // apiPageSize=2000000000 with page=2: the offset fits, but the Oracle/DB2/Sybase upper bound
        // page * size wraps to a negative int
        assertPageRejected(2, 2000000000);
        // the plain offset overflows from the third page on
        assertPageRejected(3, 2000000000);
        assertPageRejected(Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    private static void assertPageRejected(int page, int size) {
        try {
            PageSizeUtils.checkPageOffset(page, size);
            Assert.fail("page=" + page + " size=" + size + " must be rejected");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void pageParamsStillApplyDefaults() {
        Map<String, Object> params = new HashMap<>();
        Assert.assertEquals(1, PageSizeUtils.getPageFromParams(params));
        Assert.assertEquals(10, PageSizeUtils.getSizeFromParams(params));
    }

    /**
     * A caller-chosen page size is capped at the management console's own limit: two billion rows per
     * page used to pass and turned every paged API into a full-table pull.
     */
    @Test
    public void requestedPageSizeIsCappedAtTheConsoleLimit() {
        Assert.assertEquals(com.cs.persistence.util.PageUtils.MAX_PAGE_SIZE, PageSizeUtils.getSizeFromParams(
                Collections.singletonMap(Constants.PARAM_PAGE_SIZE, "2000000000")));
        Assert.assertEquals(com.cs.persistence.util.PageUtils.MAX_PAGE_SIZE, PageSizeUtils.getSizeFromParams(
                Collections.singletonMap(Constants.PARAM_PAGE_SIZE, String.valueOf(com.cs.persistence.util.PageUtils.MAX_PAGE_SIZE + 1))));
        Assert.assertEquals(com.cs.persistence.util.PageUtils.MAX_PAGE_SIZE, PageSizeUtils.getSizeFromParams(
                Collections.singletonMap(Constants.PARAM_PAGE_SIZE, String.valueOf(com.cs.persistence.util.PageUtils.MAX_PAGE_SIZE))));
        // sizes below the limit are the caller's choice
        Assert.assertEquals(1, PageSizeUtils.getSizeFromParams(Collections.singletonMap(Constants.PARAM_PAGE_SIZE, "1")));
        Assert.assertEquals(500, PageSizeUtils.getSizeFromParams(Collections.singletonMap(Constants.PARAM_PAGE_SIZE, "500")));
    }
}
