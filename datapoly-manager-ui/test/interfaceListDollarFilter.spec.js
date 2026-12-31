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

describe('interface list: dollar substitution filter', () => {
  it('offers a clearable yes/no select bound to dollarAllowed', () => {
    expect(source).toMatch(/<el-select v-model="dollarAllowed"/)
    expect(source).toMatch(/v-model="dollarAllowed"[\s\S]*?:clearable="true"/)
    expect(source).toMatch(/v-model="dollarAllowed"[\s\S]*?:placeholder="\$t\('interface\.dollarAllowed'\)"/)
    expect(source).toMatch(/v-model="dollarAllowed"[\s\S]*?<el-option :key=true[\s\S]*?:value=true/)
    expect(source).toMatch(/v-model="dollarAllowed"[\s\S]*?<el-option :key=false[\s\S]*?:value=false/)
  })

  it('starts unfiltered and sends the chosen value with the list query', async () => {
    const data = list.data.call({ $t: key => key })
    expect(data.dollarAllowed).toBeNull()

    const page = Object.assign({}, data, list.methods, {
      $t: key => key,
      $http: vi.fn(() => Promise.resolve({
        data: { code: 0, pagination: { page: 1, size: 10, total: 0 }, data: [] }
      }))
    })
    page.dollarAllowed = true
    list.methods.loadData.call(page)
    await flush()

    const request = page.$http.mock.calls[0][0]
    expect(request.url).toBe('/datapoly/manager/api/v1/assignment/list')
    expect(JSON.parse(request.data).dollarAllowed).toBe(true)
  })
})
