// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSessionUtils from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue', {
  '../../utils/debugSession.js': debugSessionUtils,
  '../../utils/debugStorage.js': debugStorage
})

/** The page as the save and debug paths see it; the post script's editor is mounted unless editorText is null. */
function pageWith (engine, editorText, stored) {
  const refs = {
    form: { validate: cb => cb(true) },
    sqlEditors: { queryContent: () => ['select 1'] },
    graphqlEditer: { queryContent: () => ['{ a }'] }
  }
  if (null !== editorText) {
    refs.postScriptEditer = { queryContent: () => [editorText], resetEditor: vi.fn(), markRuntimeError: vi.fn() }
  }
  const data = common.data.call({ $t: key => key })
  return Object.assign({}, data, common.methods, {
    $t: key => key,
    $alert: vi.fn(),
    $message: vi.fn(),
    $router: { push: vi.fn() },
    $route: { query: {} },
    $http: vi.fn(() => Promise.resolve({ data: { code: 0, data: { answer: null, logs: '', types: [] } } })),
    $refs: refs,
    createParam: Object.assign({}, data.createParam, {
      id: 1, dataSourceId: 4, engine, postScript: stored === undefined ? null : stored
    }),
    inputParams: [],
    outputParams: []
  })
}

describe('interface post script', () => {
  it('is offered in the Interface Config tab on the SQL and GraphQL engines only, empty by default', () => {
    expect(source).toMatch(/<el-row v-if="createParam\.engine==='SQL' \|\| createParam\.engine==='GRAPHQL'">\s*<el-col :span="24">\s*<el-form-item[^>]*>[\s\S]*?<script-editer ref="postScriptEditer"/)
    // the SCRIPT engine's own row, the timeout, stays its own
    expect(source).toMatch(/<el-row v-if="createParam\.engine==='SCRIPT'">\s*<el-col :span="24">\s*<el-form-item :label="\$t\('common2\.scriptTimeoutSeconds'\)"/)
    expect(common.data.call({ $t: key => key }).createParam.postScript).toBeNull()
  })

  it('loads the detail value, resets the mounted editor, and falls back to null', () => {
    const page = pageWith('SQL', '', null)
    page.mergeFormatMap = () => []
    page.applyAssignmentDetail({ id: 1, formatMap: [], engine: 'SQL', sqlList: [], postScript: 'return result' })
    expect(page.createParam.postScript).toBe('return result')
    expect(page.$refs.postScriptEditer.resetEditor).toHaveBeenCalledWith('return result')

    page.applyAssignmentDetail({ id: 1, formatMap: [], engine: 'GRAPHQL', sqlList: [] })
    expect(page.createParam.postScript).toBeNull()
    expect(page.$refs.postScriptEditer.resetEditor).toHaveBeenLastCalledWith('')
  })

  it("submits the editor's text with the create and update bodies; blank is null", () => {
    const page = pageWith('SQL', '  return result  ')
    common.methods.handleCreateSave.call(page, ['select 1'])
    expect(JSON.parse(page.$http.mock.calls[0][0].data).postScript).toBe('  return result  ')

    common.methods.handleUpdateSave.call(page, ['select 1'])
    expect(JSON.parse(page.$http.mock.calls[1][0].data).postScript).toBe('  return result  ')

    const blank = pageWith('GRAPHQL', '   ')
    common.methods.handleCreateSave.call(blank, ['{ a }'])
    expect(JSON.parse(blank.$http.mock.calls[0][0].data).postScript).toBeNull()
  })

  it('hands the stored text on untouched on the SCRIPT engine, where the column is never run', () => {
    const page = pageWith('SCRIPT', null, 'return result')
    common.methods.handleCreateSave.call(page, ['return 1'])
    expect(JSON.parse(page.$http.mock.calls[0][0].data).postScript).toBe('return result')
  })

  it('carries the post script into the debug run, so the drawer answers as the gateway would', async () => {
    const page = pageWith('SQL', 'return result')
    page.handleExecuteDebug()
    await Promise.resolve()
    const call = page.$http.mock.calls.find(c => String(c[0].url).endsWith('/assignment/debug'))
    expect(call).toBeTruthy()
    expect(JSON.parse(call[0].data).postScript).toBe('return result')
  })

  it('keeps the typed text across a switch to the SCRIPT engine, which unmounts the editor', () => {
    const page = pageWith('SQL', 'return result')
    page.createParam.engine = 'SCRIPT'
    common.watch['createParam.engine'].call(page)
    expect(page.createParam.postScript).toBe('return result')
  })

  it('marks a run-time failure in the editor holding the script that failed', () => {
    const page = pageWith('SQL', 'return result')
    expect(page.markRuntimeErrorAt('post', 2, 'boom')).toBe(true)
    expect(page.$refs.postScriptEditer.markRuntimeError).toHaveBeenCalledWith(2, 'boom')

    // the SCRIPT engine's own script: its editor
    const script = pageWith('SCRIPT', null)
    script.$refs.scriptEditer = { markRuntimeError: vi.fn() }
    expect(script.markRuntimeErrorAt(undefined, 1, 'boom')).toBe(true)
    expect(script.$refs.scriptEditer.markRuntimeError).toHaveBeenCalledWith(1, 'boom')

    // the SQL engine's own failure has no script editor to mark
    expect(page.markRuntimeErrorAt('script', 2, 'boom')).toBe(false)
    expect(page.markRuntimeErrorAt('post', 0, 'boom')).toBe(false)
  })
})
