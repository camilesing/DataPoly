// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.util;

import com.cs.common.dto.PageResult;
import com.cs.common.dto.PageResult.Pagination;
import com.github.pagehelper.PageHelper;

import java.util.*;
import java.util.function.Supplier;

/**
 * Pagination utilities
 */
public final class PageUtils {

    /**
     * Upper bound applied when a caller omits or passes a non-positive page size. The old
     * {@code Integer.MAX_VALUE} default turned "no size given" into an unbounded full-table
     * load behind every list endpoint (the access log in particular).
     */
    public static final int MAX_PAGE_SIZE = 1000;

    public static <E> PageResult<E> getPage(Supplier<List<E>> method, Integer pageNum, Integer pageSize) {
        if (null == pageNum || pageNum <= 0) {
            pageNum = 1;
        }
        if (null == pageSize || pageSize <= 0) {
            pageSize = MAX_PAGE_SIZE;
        } else if (pageSize > MAX_PAGE_SIZE) {
            pageSize = MAX_PAGE_SIZE;
        }

        // PageHelper multiplies (pageNum - 1) * pageSize in int: one page number further and the product
        // wraps around to a negative OFFSET, which the database rejects (MySQL: syntax error, PostgreSQL:
        // "OFFSET must not be negative") instead of answering the empty page such an offset describes
        int maxPageNum = Integer.MAX_VALUE / pageSize + 1;
        if (pageNum > maxPageNum) {
            pageNum = maxPageNum;
        }

        com.github.pagehelper.Page<E> originPage = PageHelper.startPage(pageNum, pageSize);
        PageResult<E> resultPage = new PageResult<>();
        try {
            resultPage.setData(method.get());
        } finally {
            // PageHelper drops its thread-local page when the intercepted query has run; a supplier that
            // throws before its first query leaves it behind, and the next query on this thread — the next
            // request's — would be paginated by it
            PageHelper.clearPage();
        }

        Pagination pagination = new Pagination();
        pagination.setTotal((int) originPage.getTotal());
        if (0 == originPage.getPageSize()) {
            pagination.setPage(pageNum);
            pagination.setSize(pageSize);
        } else {
            pagination.setPage(originPage.getPageNum());
            pagination.setSize(originPage.getPageSize());
        }
        resultPage.setPagination(pagination);

        return resultPage;
    }

    /**
     * In-memory pagination
     */
    public static <E> PageResult<E> getPage(List<E> pagingList, int pageNum, int pageSize) {
        Pagination pagination = new Pagination();
        PageResult<E> page = new PageResult<>();
        if (pageNum <= 0 || pageSize <= 0) {
            pagination.setTotal(pagingList.size());
            pagination.setPage(0);
            pagination.setSize(0);
            page.setPagination(pagination);
            page.setData(pagingList);
        } else {
            pagination.setTotal(pagingList.size());
            pagination.setPage(pageNum);
            pagination.setSize(pageSize);

            page.setPagination(pagination);
            page.setData(subList(pagingList, pageNum, pageSize));
        }

        return page;
    }

    private static <E> List<E> subList(List<E> list, int pageNum, int pageSize) {
        int size = list.size();
        List<E> result = new ArrayList<>();
        // in long: (pageNum - 1) * pageSize overflows an int for a large page number, and the negative index
        // then surfaced as an IndexOutOfBoundsException instead of the empty page it describes
        long idx = (long) (pageNum - 1) * pageSize;
        long end = idx + pageSize;
        while (idx < size && idx < end) {
            result.add(list.get((int) idx));
            idx++;
        }

        return result;
    }

}
