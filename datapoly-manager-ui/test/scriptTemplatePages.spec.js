// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'

const router = readFileSync(new NodeURL('../src/router/index.js', import.meta.url), 'utf8')
const menu = readFileSync(new NodeURL('../src/utils/menuVisibility.js', import.meta.url), 'utf8')
const listSource = readFileSync(new NodeURL('../src/views/template/list.vue', import.meta.url), 'utf8')
const list = loadViewOptions('../../src/views/template/list.vue')
const common = loadViewOptions('../../src/views/template/common.vue')

/** A page as its methods see it. */
function pageWith (options, http) {
  return Object.assign({}, options.data ? options.data.call({ $t: key => key, $route: { query: {} } }) : {}, options.methods, {
    $t: key => key, $message: vi.fn(), $alert: vi.fn(), $confirm: vi.fn(() => Promise.resolve()),
    $router: { push: vi.fn() }, $http: http || vi.fn(() => Promise.resolve({ data: { code: 0 } })),
    $can: () => true, $refs: {}
  })
}

describe('the script template pages (round 3, D2)', () => {
  it('live under the interface menu behind SCRIPT_FUNCTION R, with the editor hidden', () => {
    expect(router).toMatch(/path: '\/interface\/template',[\s\S]*?name: 'menu\.scriptTemplate'/)
    expect(router).toMatch(/path: '\/interface\/template\/detail',[\s\S]*?hidden: true/)
    expect(menu).toMatch(/"\/interface\/template": "SCRIPT_FUNCTION"/)
  })

  it('list: create behind C, edit and delete only for a user\'s template, copy for a built-in', () => {
    expect(listSource).toMatch(/v-if="\$can\('SCRIPT_FUNCTION','C'\)"[\s\S]*?handleAdd/)
    expect(listSource).toMatch(/\$can\('SCRIPT_FUNCTION','U'\) && !scope\.row\.builtin/)
    expect(listSource).toMatch(/\$can\('SCRIPT_FUNCTION','D'\) && !scope\.row\.builtin/)
    expect(listSource).toMatch(/\$can\('SCRIPT_FUNCTION','C'\) && scope\.row\.builtin/)
    const page = pageWith(list)
    page.handleUpdate(0, { id: 7 }, true)
    expect(page.$router.push).toHaveBeenCalledWith({ path: '/interface/template/detail', query: { id: 7, copy: '1' } })
  })

  it('editor: a built-in opens read-only, a copy drops the id and appends the suffix, the save posts the body as the editor holds it', async () => {
    const template = { id: 7, name: 'paged', description: 'd', engine: 'SQL', script: 'select 1', params: '[{"name":"id","type":"LONG"}]', postScript: 'return result', builtin: true, enabled: true }
    const page = pageWith(common, vi.fn(() => Promise.resolve({ data: { code: 0, data: template } })))
    page.$route = { query: { id: 7, copy: '1' } }
    common.mounted.call(page)
    await Promise.resolve()
    expect(page.copying).toBe(true)
    expect(page.builtin).toBe(true)
    expect(page.readonly).toBe(false)
    expect(page.form.id).toBeNull()
    expect(page.form.name).toBe('paged-tpl.copySuffix')
    expect(page.form.params).toEqual([{ name: 'id', type: 'LONG' }])
    page.handleSave()
    const call = page.$http.mock.calls.find(c => String(c[0].url).endsWith('/script-template/create'))
    expect(call).toBeTruthy()
    const body = JSON.parse(call[0].data)
    expect(body.id).toBeNull()
    expect(body.engine).toBe('SQL')
    expect(body.script).toBe('select 1')
    expect(body.postScript).toBe('return result')
    expect(body.params).toEqual([{ name: 'id', type: 'LONG', location: undefined, isArray: false, required: false, defaultValue: null, remark: null }])
  })

  it('editor: the prefill from the interface page fills a new template with the page\'s recipe', () => {
    window.sessionStorage.setItem('dp.template.prefill', JSON.stringify({
      engine: 'SCRIPT', script: 'return 1', postScript: null,
      params: [{ name: 'a', type: 'STRING', location: 'REQUEST_FORM', required: true, validationExpr: "#value == 'x'" }]
    }))
    const page = pageWith(common)
    page.$route = { query: { prefill: '1' } }
    common.mounted.call(page)
    expect(page.form.engine).toBe('SCRIPT')
    expect(page.form.script).toBe('return 1')
    expect(page.form.params[0]).toMatchObject({ name: 'a', required: true, validationExpr: "#value == 'x'" })
    expect(page.form.params[0].id).toBeTruthy()
    expect(window.sessionStorage.getItem('dp.template.prefill')).toBeNull()
  })
})
