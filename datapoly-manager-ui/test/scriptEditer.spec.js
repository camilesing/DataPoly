// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'
import { keymap } from '@codemirror/view'
import { buildGroovyCompletionSource } from '../src/utils/scriptCompletion'
import * as scriptLint from '../src/utils/scriptLint'

const view = loadViewOptions('../../src/components/codeEditer/scriptEditer.vue', {
  '../../utils/scriptCompletion.js': { buildGroovyCompletionSource },
  '../../utils/scriptLint.js': scriptLint,
  '@codemirror/view': { keymap }
})

// data() is called on the context itself, as Vue does: the completion source closes over that context
function editor () {
  const ctx = { $http: () => Promise.resolve({ data: { code: 0, data: { ok: true, diagnostics: [] } } }), $t: key => key }
  return Object.assign(ctx, view.data.call(ctx), view.methods, view.computed)
}

describe('scriptEditer on the wrapper', () => {
  it('setTableHints keeps the catalog whole for the source, and copies an older plain list', () => {
    const ctx = editor()
    const catalog = { items: [{ value: 'db.x( )' }], modules: [{ name: 'db', methods: [] }], snippets: [] }
    view.methods.setTableHints.call(ctx, catalog)
    expect(ctx.completionCatalog).toBe(catalog)

    const list = [{ value: 'db.y( )' }]
    view.methods.setTableHints.call(ctx, list)
    expect(ctx.completionCatalog).toEqual({ items: list })
    view.methods.setTableHints.call(ctx, null)
    expect(ctx.completionCatalog).toEqual({ items: [] })
  })

  it('the source is built once per editor and reads the catalog of its own editor', () => {
    const first = editor()
    const second = editor()
    view.methods.setTableHints.call(first, { items: [], modules: [{ name: 'db', methods: [{ name: 'a', params: [] }] }], snippets: [] })
    const context = text => ({ state: { doc: { sliceString: (f, t) => text.slice(f, t) } }, pos: text.length })
    expect(first.completionSource(context('db.')).options.map(option => option.label)).toEqual(['a'])
    expect(second.completionSource(context('db.'))).toBeNull()
  })

  it('lints: the validate endpoint is asked with the page\'s http, the status line reads the last answer', () => {
    const ctx = editor()
    ctx.lintStatus = { ok: false, count: 2, empty: false }
    expect(ctx.lintStatusText()).toBe('common2.lintProblems')
    ctx.lintStatus = { ok: true, count: 0, empty: false }
    expect(ctx.lintStatusText()).toBe('common2.lintOk')
    ctx.lintStatus = { ok: true, count: 0, empty: true }
    expect(ctx.lintStatusText()).toBe('')
    view.created.call(ctx)
    expect(ctx.editorExtensions).toHaveLength(3)
  })

  it('resetEditor hands the script to the page unchanged and queryContent reads it back', () => {
    const ctx = editor()
    view.methods.resetEditor.call(ctx, 'println 1')
    expect(ctx.value).toBe('println 1')
    expect(view.methods.queryContent.call(ctx)).toEqual(['println 1'])
    expect(view.data.call({ keywordHints: [] }).completionSource).toBeTypeOf('function')
  })
})
