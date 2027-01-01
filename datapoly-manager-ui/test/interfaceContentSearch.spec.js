// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'

const list = loadViewOptions('../../src/views/interface/list.vue')
const source = readFileSync(new NodeURL('../src/views/interface/list.vue', import.meta.url), 'utf8')

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

/** The list page with the two requests it makes answered by the given fakes. */
function pageWith (listAnswer, contentAnswer) {
  const data = list.data.call({ $t: key => key })
  return Object.assign({}, data, list.methods, {
    $t: (key, args) => key + (args ? ':' + JSON.stringify(args) : ''),
    $http: vi.fn(request => Promise.resolve(
      /search-content/.test(request.url) ? contentAnswer : listAnswer))
  })
}

const hit = { apiId: 11, name: 'order-detail', path: '/order/detail', engine: 'SCRIPT', online: true, commitId: 77, line: 2, snippet: "// the balance check" }

describe('interface list: content search', () => {
  it('offers a content keyword and an engine select next to the name filter, and a hits panel above the table', () => {
    expect(source).toMatch(/<el-input :placeholder="\$t\('interface\.searchByContent'\)"[\s\S]*?v-model="contentKeyword"[\s\S]*?:maxlength="200"/)
    expect(source).toMatch(/<el-select v-model="contentEngine"[\s\S]*?:value="'SCRIPT'"/)
    expect(source).toMatch(/<el-select v-model="contentEngine"[\s\S]*?:value="'GRAPHQL'"/)
    // the panel sits before the table and lists a row per hit
    const panelAt = source.indexOf('class="content-hits"')
    expect(panelAt).toBeGreaterThan(-1)
    expect(panelAt).toBeLessThan(source.indexOf(':data="tableData"'))
    expect(source).toMatch(/v-for="hit in contentHits"[\s\S]*?@click="openContentHit\(hit\)"/)
    const data = list.data.call({ $t: key => key })
    expect(data.contentKeyword).toBeNull()
    expect(data.contentEngine).toBeNull()
    expect(data.contentHits).toEqual([])
  })

  it('asks the search endpoint with the trimmed keyword and the engine on every list load', async () => {
    const page = pageWith({ data: { code: 0, pagination: { page: 1, size: 10, total: 0 }, data: [] } },
      { data: { code: 0, data: [hit] } })
    page.contentKeyword = '  balance  '
    page.contentEngine = 'SCRIPT'
    list.methods.loadData.call(page)
    await flush()
    const search = page.$http.mock.calls.map(c => c[0]).find(r => /search-content/.test(r.url))
    expect(search.method).toBe('POST')
    expect(JSON.parse(search.data)).toEqual({ keyword: 'balance', engine: 'SCRIPT' })
    expect(page.contentHits).toEqual([hit])
    // the name filter and the content search are independent: both go out
    expect(page.$http.mock.calls.map(c => c[0].url)).toContain('/datapoly/manager/api/v1/assignment/list')
  })

  it('asks nothing and drops the panel without a keyword; a failed answer clears the hits', async () => {
    const page = pageWith({ data: { code: 0, pagination: { page: 1, size: 10, total: 0 }, data: [] } },
      { data: { code: 0, data: [hit] } })
    page.contentHits = [hit]
    list.methods.loadData.call(page)
    await flush()
    expect(page.$http.mock.calls.map(c => c[0].url).some(r => /search-content/.test(r.url))).toBe(false)
    expect(page.contentHits).toEqual([])

    const failing = pageWith({ data: { code: 0, pagination: { page: 1, size: 10, total: 0 }, data: [] } },
      { data: { code: 1, message: 'nope' } })
    failing.contentKeyword = 'balance'
    list.methods.loadData.call(failing)
    await flush()
    expect(failing.contentHits).toEqual([])
  })

  it('a slow answer to an earlier keyword does not overwrite the newer one', async () => {
    const page = Object.assign({}, list.data.call({ $t: key => key }), list.methods, { $t: key => key })
    const answers = []
    page.$http = vi.fn(request => {
      if (/search-content/.test(request.url)) {
        return new Promise(resolve => answers.push(keyword => resolve({ data: { code: 0, data: [{ ...hit, snippet: keyword }] } })))
      }
      return Promise.resolve({ data: { code: 0, pagination: { page: 1, size: 10, total: 0 }, data: [] } })
    })
    page.contentKeyword = 'first'
    list.methods.loadContentHits.call(page)
    page.contentKeyword = 'second'
    list.methods.loadContentHits.call(page)
    expect(answers.length).toBe(2)
    answers[1]('second')
    answers[0]('first')
    await flush()
    expect(page.contentHits.map(h => h.snippet)).toEqual(['second'])
  })

  it('clear drops the keyword and the panel; a row opens the API detail', async () => {
    const page = pageWith({ data: { code: 0, pagination: { page: 1, size: 10, total: 0 }, data: [] } },
      { data: { code: 0, data: [hit] } })
    page.$router = { push: vi.fn() }
    page.contentKeyword = 'balance'
    list.methods.loadContentHits.call(page)
    await flush()
    expect(page.contentHits.length).toBe(1)
    list.methods.clearContentSearch.call(page)
    expect(page.contentKeyword).toBeNull()
    expect(page.contentHits).toEqual([])
    list.methods.openContentHit.call(page, hit)
    expect(page.$router.push).toHaveBeenCalledWith({ path: '/interface/detail', query: { id: 11 } })
  })
})
