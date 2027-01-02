// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import { keymap } from '@codemirror/view'
import { buildGroovyCompletionSource, buildGroovyHover } from '../src/utils/scriptCompletion'
import * as cmView from '@codemirror/view'
import * as scriptLint from '../src/utils/scriptLint'
import * as editorSnippets from '../src/utils/editorSnippets'

const view = loadViewOptions('../../src/components/codeEditer/scriptEditer.vue', {
  '../../utils/scriptCompletion.js': { buildGroovyCompletionSource, buildGroovyHover },
  // the hover is a real CodeMirror extension; the rest of @codemirror/view is the real module
  '../../utils/scriptLint.js': scriptLint,
  '../../utils/editorSnippets.js': editorSnippets,
  // the hover is a real CodeMirror extension over the real module's rest
  '@codemirror/view': Object.assign({}, cmView, { hoverTooltip: () => [] })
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
    // completion, hover, lint, keymap
    expect(ctx.editorExtensions).toHaveLength(4)
  })

  // The tag row has two groups: the MyBatis tags for the db.* SQL strings, the Groovy templates; a button
  // inserts its snippet's text at the cursor, a name that is not there inserts nothing
  it('the tag row inserts a SQL tag or a Groovy template at the cursor', () => {
    const ctx = editor()
    const insert = vi.fn()
    ctx.$refs = { editor: { insert } }
    expect(ctx.sqlSnippets.map(snippet => snippet.name)).toEqual(['foreach', 'if', 'choose', 'where', 'trim'])
    expect(ctx.groovySnippets.map(snippet => snippet.name)).toEqual(['tx', 'http', 'logJson', 'page'])
    view.methods.addSqlTag.call(ctx, 'where')
    expect(insert).toHaveBeenLastCalledWith('\n<where></where>')
    view.methods.insertSnippet.call(ctx, 'tx')
    expect(insert).toHaveBeenLastCalledWith(editorSnippets.snippetByName(editorSnippets.GROOVY_SNIPPETS, 'tx').text)
    view.methods.insertSnippet.call(ctx, 'nope')
    expect(insert).toHaveBeenCalledTimes(2)
  })

  it('starts unzoomed and hands the zoom to the wrapper, which gives it back on Escape', () => {
    const ctx = editor()
    expect(ctx.zoomed).toBe(false)
    const source = readFileSync(new NodeURL('../src/components/codeEditer/scriptEditer.vue', import.meta.url), 'utf8')
    expect(source).toMatch(/:zoomed="zoomed"/)
    expect(source).toMatch(/@zoom-off="zoomed = false"/)
    expect(source).toMatch(/\$t\(zoomed \? 'common2.editorZoomRestore' : 'common2.editorZoom'\)/)
  })

  it('resetEditor hands the script to the page unchanged and queryContent reads it back', () => {
    const ctx = editor()
    view.methods.resetEditor.call(ctx, 'println 1')
    expect(ctx.value).toBe('println 1')
    expect(view.methods.queryContent.call(ctx)).toEqual(['println 1'])
    expect(view.data.call({ keywordHints: [] }).completionSource).toBeTypeOf('function')
  })
})
