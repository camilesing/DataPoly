// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.util;

import com.cs.common.dto.PageResult;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PageUtilsTest {

    @After
    public void clearPageHelper() {
        com.github.pagehelper.PageHelper.clearPage();
    }

    @Test
    public void testInMemoryPaginationSlicesList() {
        List<Integer> data = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            data.add(i);
        }
        PageResult<Integer> page = PageUtils.getPage(data, 2, 10);
        assertEquals(25, page.getPagination().getTotal());
        assertEquals(2, page.getPagination().getPage());
        assertEquals(10, page.getPagination().getSize());
        assertEquals(Arrays.asList(11, 12, 13, 14, 15, 16, 17, 18, 19, 20), page.getData());
    }

    @Test
    public void testInMemoryPaginationLastPartialPage() {
        List<Integer> data = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            data.add(i);
        }
        PageResult<Integer> page = PageUtils.getPage(data, 3, 10);
        assertEquals(Arrays.asList(21, 22, 23, 24, 25), page.getData());
    }

    @Test
    public void testInMemoryPaginationBeyondEndIsEmpty() {
        PageResult<Integer> page = PageUtils.getPage(Arrays.asList(1, 2, 3), 5, 10);
        assertTrue(page.getData().isEmpty());
        assertEquals(3, page.getPagination().getTotal());
    }

    @Test
    public void testInMemoryPaginationWithAnOffsetThatOverflowsAnIntYieldsAnEmptyPage() {
        // (pageNum - 1) * pageSize wrapped around to a negative int, and list.get(negative) answered with an
        // IndexOutOfBoundsException instead of the empty page such an offset describes
        List<Integer> data = Arrays.asList(1, 2, 3);
        int[][] pagings = {
                {Integer.MAX_VALUE, 2},
                {Integer.MAX_VALUE, Integer.MAX_VALUE},
                {46342, 46342},          // (page - 1) * page size just past Integer.MAX_VALUE
                {Integer.MAX_VALUE, 1},  // the offset itself still fits: simply past the end
                {2, Integer.MAX_VALUE}};
        for (int[] paging : pagings) {
            PageResult<Integer> page = PageUtils.getPage(data, paging[0], paging[1]);
            assertTrue(paging[0] + "/" + paging[1], page.getData().isEmpty());
            assertEquals(paging[0] + "/" + paging[1], 3, page.getPagination().getTotal());
        }
    }

    @Test
    public void testInMemoryPaginationInvalidInputReturnsWholeList() {
        PageResult<Integer> page = PageUtils.getPage(Arrays.asList(1, 2, 3), 0, 0);
        assertEquals(Arrays.asList(1, 2, 3), page.getData());
        assertEquals(0, page.getPagination().getPage());
        assertEquals(0, page.getPagination().getSize());
    }

    @Test
    public void testPageHelperVariantWrapsSupplierResult() {
        PageResult<String> page = PageUtils.getPage(() -> Arrays.asList("a", "b"), 1, 10);
        assertEquals(Arrays.asList("a", "b"), page.getData());
        assertEquals(1, page.getPagination().getPage());
        assertEquals(10, page.getPagination().getSize());
    }

    @Test
    public void testPageHelperVariantDefaultsInvalidPaging() {
        PageResult<String> page = PageUtils.getPage(() -> Arrays.asList("a"), null, 0);
        // page defaults to 1; an omitted/non-positive size falls back to the bounded default
        assertEquals(1, page.getPagination().getPage());
        assertEquals(PageUtils.MAX_PAGE_SIZE, page.getPagination().getSize());
        assertEquals(Arrays.asList("a"), page.getData());
    }

    @Test
    public void testPageHelperVariantKeepsTheOffsetInsideAnInt() {
        // (pageNum - 1) * pageSize is multiplied in int by PageHelper; one page number past that product and
        // the OFFSET went negative, which the database rejects instead of answering an empty page
        int size = PageUtils.MAX_PAGE_SIZE; // (2147484 - 1) * 1000 is the last product that still fits
        int[] pageNums = {2147484, 2147485, Integer.MAX_VALUE};
        for (int pageNum : pageNums) {
            PageResult<String> page = PageUtils.getPage(() -> {
                com.github.pagehelper.Page<?> local = com.github.pagehelper.PageHelper.getLocalPage();
                assertTrue(pageNum + ": offset " + local.getStartRow(), local.getStartRow() >= 0);
                return Arrays.asList("a");
            }, pageNum, size);
            assertTrue(pageNum + ": page " + page.getPagination().getPage(),
                    page.getPagination().getPage() <= 2147484);
        }
    }

    @Test
    public void testPageHelperVariantDropsTheThreadLocalPageWhenTheSupplierThrows() {
        try {
            PageUtils.getPage(() -> {
                throw new IllegalStateException("no query ran");
            }, 1, 10);
            fail("the supplier's exception must propagate");
        } catch (IllegalStateException expected) {
            // the point is what is left behind, not the exception itself
        }
        // the page stayed thread-local after a failed supplier, and paginated the next query on this thread
        assertNull(com.github.pagehelper.PageHelper.getLocalPage());
    }

    @Test
    public void testPageHelperVariantCapsOversizedPageSize() {
        PageResult<String> page = PageUtils.getPage(() -> Arrays.asList("a"), 1, Integer.MAX_VALUE);
        // an attacker-supplied size cannot bypass the cap and force a full-table load
        assertEquals(PageUtils.MAX_PAGE_SIZE, page.getPagination().getSize());
    }
}
