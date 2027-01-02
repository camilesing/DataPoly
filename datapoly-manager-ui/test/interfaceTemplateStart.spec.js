// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSessionUtils from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue', {
  '../../utils/debugSession.js': debugSessionUtils,
  '../../utils/debugStorage.js': debugStorage
})

/** The interface page on a new API, with the template choices loaded. */
function pageWith () {
  const data = common.data.call({ $t: key => key })
  const page = Object.assign({}, data, common.methods, {
    $t: key => key, $message: vi.fn(), $alert: vi.fn(), $confirm: vi.fn(() => Promise.resolve()),
    $router: { push: vi.fn() }, $route: { query: {} },
    $can: () => true,
    $nextTick: fn => fn(),
    $http: vi.fn(() => Promise.resolve({ data: { code: 0, data: [
      { id: 1, name: 'paged', engine: 'SQL', script: 'select 1', params: '[{"name":"id","type":"LONG","location":"REQUEST_FORM","required":true}]', postScript: 'return result' },
      { id: 2, name: 'tx', engine: 'SCRIPT', script: 'return 1', params: null, postScript: null }
    ] } })),
    $refs: {
      sqlEditors: { resetEditor: vi.fn(), queryContent: () => ['select 1'] },
      scriptEditer: { resetEditor: vi.fn(), queryContent: () => [''] },
      graphqlEditer: { resetEditor: vi.fn(), queryContent: () => ['{ a }'] },
      postScriptEditer: { resetEditor: vi.fn(), queryContent: () => [''] }
    },
    inputParams: [],
    createParam: Object.assign({}, data.createParam, { engine: 'SQL', dataSourceId: 4 })
  })
  return page
}

describe('the interface page and the templates (round 3, D3)', () => {
  it('offers every enabled template to a new API and the SCRIPT ones to the editor', async () => {
    expect(source).toMatch(/v-if="!isUpdatePage\(\) && templateChoices\.length"[\s\S]*?@change="applyTemplate"/)
    expect(source).toMatch(/v-if="createParam\.engine==='SCRIPT' && scriptTemplates\.length"[\s\S]*?@change="fillScriptFromTemplate"/)
    expect(source).toMatch(/v-if="\$can\('SCRIPT_FUNCTION','C'\)"[\s\S]*?@click="saveAsTemplate"/)
    const page = pageWith()
    page.loadTemplateChoices()
    await Promise.resolve()
    expect(page.templateChoices.map(t => t.id)).toEqual([1, 2])
    expect(page.scriptTemplates.map(t => t.id)).toEqual([2])
  })

  it('starting from a template fills the engine, the body, the parameter table and the post script, saving nothing', async () => {
    const page = pageWith()
    page.loadTemplateChoices()
    await Promise.resolve()
    page.applyTemplate(1)
    expect(page.createParam.engine).toBe('SQL')
    expect(page.createParam.sqls).toEqual(['select 1'])
    expect(page.$refs.sqlEditors.resetEditor).toHaveBeenCalled()
    expect(page.inputParams.map(p => p.name)).toEqual(['id'])
    expect(page.inputParams[0].id).toBeTruthy()
    expect(page.createParam.postScript).toBe('return result')
    expect(page.$refs.postScriptEditer.resetEditor).toHaveBeenCalledWith('return result')
    page.applyTemplate(2)
    expect(page.createParam.engine).toBe('SCRIPT')
    expect(page.createParam.script).toBe('return 1')
    expect(page.$refs.scriptEditer.resetEditor).toHaveBeenCalledWith('return 1')
    expect(page.createParam.postScript).toBeNull()
    expect(page.$http.mock.calls.filter(c => /script-template\/(create|update)/.test(c[0].url))).toHaveLength(0)
  })

  it('filling the script asks before replacing a non-empty editor, and saves the recipe as a template for the template page', async () => {
    const page = pageWith()
    page.loadTemplateChoices()
    await Promise.resolve()
    page.fillScriptFromTemplate(2)
    expect(page.createParam.script, 'the editor was empty: filled without asking').toBe('return 1')
    page.$refs.scriptEditer.queryContent = () => ['return 9']
    page.fillScriptFromTemplate(2)
    expect(page.$confirm).toHaveBeenCalledTimes(1)
    expect(page.createParam.script, 'nothing before the answer').toBe('return 1')
    await Promise.resolve()
    expect(page.createParam.script).toBe('return 1')
    // save as template: the stash carries the recipe, the template page opens on it
    page.createParam.engine = 'SCRIPT'
    page.$refs.scriptEditer.queryContent = () => ['return 42']
    page.inputParams = [{ id: 'a', name: 'q', type: 'STRING', location: 'REQUEST_FORM', required: true, defaultValue: null, remark: null, validationRegex: '[a-z]+' }]
    page.saveAsTemplate()
    const stashed = JSON.parse(window.sessionStorage.getItem('dp.template.prefill'))
    expect(stashed).toMatchObject({ engine: 'SCRIPT', script: 'return 42', postScript: null })
    expect(stashed.params[0]).toMatchObject({ name: 'q', validationRegex: '[a-z]+' })
    expect(page.$router.push).toHaveBeenCalledWith({ path: '/interface/template/detail', query: { prefill: '1' } })
  })
})
