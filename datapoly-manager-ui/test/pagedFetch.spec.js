// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL, fileURLToPath } from 'node:url'
import { fetchAllPages, PAGE_SIZE } from '../src/utils/pagedFetch.js'
import * as pagedFetch from '../src/utils/pagedFetch.js'
import { loadViewOptions, httpOf } from './helpers/sfcScript'

// What the backend answers for one page of a list of `total` rows
const page = (rows, total) => ({
  data: { code: 0, data: rows, pagination: { page: 1, size: PAGE_SIZE, total: total } }
})
const ids = (from, count) => Array.from({ length: count }, (_, i) => ({ id: from + i }))
const bodiesOf = request => request.mock.calls.map(call => JSON.parse(call[0].data))
const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// The backend hands the pages out one after the other
function pagedBackend (pages) {
  const request = vi.fn(() => Promise.resolve(pages.shift()))
  return request
}

describe('fetchAllPages: reading a whole list page by page', () => {
  // Regression: a dropdown asked for 2^31-1 rows in one request, and the backend clamps a page to
  // 1000 — everything past that line was missing, without a word
  it('a list that fits on one page costs one request, of 50 rows, carrying the filters of the caller', async () => {
    const request = pagedBackend([page(ids(1, 3), 3)])

    const res = await fetchAllPages(request, { url: '/x/listAll', data: { searchText: null, moduleId: 7 } })

    expect(request).toHaveBeenCalledTimes(1)
    expect(request.mock.calls[0][0]).toEqual({
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      url: '/x/listAll',
      data: JSON.stringify({ searchText: null, moduleId: 7, page: 1, size: 50 })
    })
    expect(res).toEqual({ data: { code: 0, message: undefined, data: ids(1, 3) } })
  })

  it('a longer list is read page after page and comes back as one, in order', async () => {
    const request = pagedBackend([page(ids(1, 50), 120), page(ids(51, 50), 120), page(ids(101, 20), 120)])

    const res = await fetchAllPages(request, { url: '/x/listAll', data: {} })

    expect(bodiesOf(request).map(body => body.page)).toEqual([1, 2, 3])
    expect(res.data.data).toHaveLength(120)
    expect(res.data.data[0].id).toBe(1)
    expect(res.data.data[50].id).toBe(51)
    expect(res.data.data[119].id).toBe(120)
  })

  it('stops once page * 50 reaches the total, and asks for no page beyond it', async () => {
    const request = pagedBackend([page(ids(1, 50), 100), page(ids(51, 50), 100)])

    await fetchAllPages(request, { url: '/x/listAll', data: {} })

    expect(bodiesOf(request).map(body => body.page)).toEqual([1, 2])
  })

  it('keeps going while the total says there is more, also past a page that came back short', async () => {
    const request = pagedBackend([page(ids(1, 50), 200), page(ids(51, 30), 200), page([], 200)])

    const res = await fetchAllPages(request, { url: '/x/listAll', data: {} })

    expect(bodiesOf(request).map(body => body.page)).toEqual([1, 2, 3])
    expect(res.data.data).toHaveLength(80)
  })

  it('an empty page ends the walk, whatever the total says', async () => {
    const request = pagedBackend([page([], 9000)])

    const res = await fetchAllPages(request, { url: '/x/listAll', data: {} })

    expect(request).toHaveBeenCalledTimes(1)
    expect(res.data.data).toEqual([])
  })

  it('an answer that carries no total: a page shorter than the size asked for is the last one', async () => {
    const request = pagedBackend([
      { data: { code: 0, data: ids(1, 50) } },
      { data: { code: 0, data: ids(51, 10) } }
    ])

    const res = await fetchAllPages(request, { url: '/x/listAll', data: {} })

    expect(request).toHaveBeenCalledTimes(2)
    expect(res.data.data).toHaveLength(60)
  })

  it('a page that is refused is handed on with its code and message, and no rows', async () => {
    const request = pagedBackend([{ data: { code: 403, message: 'denied' } }])

    const res = await fetchAllPages(request, { url: '/x/listAll', data: {} })

    expect(res).toEqual({ data: { code: 403, message: 'denied', data: [] } })
  })

  it('a refusal on a later page drops the rows read before it instead of showing them as the whole list', async () => {
    const request = pagedBackend([page(ids(1, 50), 120), { data: { code: 500, message: 'boom' } }])

    const res = await fetchAllPages(request, { url: '/x/listAll', data: {} })

    expect(res).toEqual({ data: { code: 500, message: 'boom', data: [] } })
  })

  it('a request that dies on the wire is left to the caller, like any other request', async () => {
    const request = vi.fn(() => Promise.reject(new Error('down')))

    await expect(fetchAllPages(request, { url: '/x/listAll', data: {} })).rejects.toThrow('down')
  })
})

function sourceFiles (dir, out = []) {
  readdirSync(dir).forEach(name => {
    const full = join(dir, name)
    if (statSync(full).isDirectory()) {
      sourceFiles(full, out)
    } else if (/\.(vue|js)$/.test(name)) {
      out.push(full)
    }
  })
  return out
}

describe('every "give me everything" list goes through the helper', () => {
  const root = fileURLToPath(new NodeURL('../src', import.meta.url))
  const files = sourceFiles(root)
  const source = name => readFileSync(new NodeURL('../src/' + name, import.meta.url), 'utf8')
  const callsIn = name => (source(name).match(/fetchAllPages\(/g) || []).length

  it('no source asks for 2147483647 rows any more', () => {
    expect(files.filter(file => readFileSync(file, 'utf8').includes('2147483647'))).toEqual([])
  })

  // The former call sites, with how many requests each one used to make
  it.each([
    ['views/interface/common.vue', 2],
    ['views/interface/list.vue', 2],
    ['views/service/search.vue', 1],
    ['views/service/interface.vue', 1],
    ['views/setting/client.vue', 1],
    ['views/mcp/tool.vue', 2]
  ])('%s reads its dropdowns through fetchAllPages (%i)', (name, calls) => {
    expect(callsIn(name)).toBe(calls)
  })

  it('the module dropdown of the MCP tool page really holds every module, past the first 1000', async () => {
    const tool = loadViewOptions('../../src/views/mcp/tool.vue', { '@/utils/pagedFetch': pagedFetch })
    const pages = []
    for (let from = 1; from <= 1201; from += PAGE_SIZE) {
      pages.push(page(ids(from, Math.min(PAGE_SIZE, 1202 - from)), 1201))
    }
    const request = pagedBackend(pages)
    const ctx = { moduleList: [], $t: key => key, $http: httpOf(request) }

    tool.methods.loadModules.call(ctx)
    await flush()

    expect(ctx.moduleList).toHaveLength(1201)
    expect(ctx.moduleList[1000].id).toBe(1001)
    expect(bodiesOf(request).map(body => body.page)).toEqual([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25])
  })

  it('a page the backend refuses is still reported by the page, in its own words', async () => {
    const tool = loadViewOptions('../../src/views/mcp/tool.vue', { '@/utils/pagedFetch': pagedFetch })
    const nativeAlert = window.alert
    window.alert = vi.fn()
    try {
      const ctx = { moduleList: [{ id: 1 }], $t: key => key, $http: httpOf(pagedBackend([{ data: { code: 500, message: 'boom' } }])) }

      tool.methods.loadModules.call(ctx)
      await flush()

      expect(window.alert).toHaveBeenCalledWith('mcp.loadFailed' + 'boom')
      // the rows the page read before are not left in the dropdown as if they were the whole list
      expect(ctx.moduleList).toEqual([])
    } finally {
      window.alert = nativeAlert
    }
  })
})
