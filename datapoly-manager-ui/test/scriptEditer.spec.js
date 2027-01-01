// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'
import { buildGroovyCompletionSource, dottedPrefixBefore } from '../src/utils/scriptCompletion'

const view = loadViewOptions('../../src/components/codeEditer/scriptEditer.vue', {
  '../../utils/scriptCompletion.js': { buildGroovyCompletionSource }
})

// the editor of a context, as the page drives it: setTableHints feeds the catalog the source reads
function editor () {
  return Object.assign({}, view.data(), view.methods)
}

/** A completion context stand-in: the document and the cursor, matchBefore/pos as the source uses them. */
function contextAt (text, pos) {
  const doc = { sliceString: (from, to) => text.slice(from, to) }
  return { state: { doc }, pos: pos === undefined ? text.length : pos }
}

describe('scriptEditer: the completion source over the /completions catalog', () => {
  const catalog = [
    { meta: 'Query all data list', caption: 'db.selectAll(String sqlOrXml)', value: 'db.selectAll( )', score: 1 },
    { meta: 'Query single result', caption: 'db.selectOne(String sqlOrXml)', value: 'db.selectOne( )', score: 1 },
    { meta: 'Put value', caption: 'cache.put(String key, String value, long ttl)', value: 'cache.put( )', score: 1 },
    { meta: 'foreach', caption: 'foreach', value: 'for(item in collection){\n\t\n}', score: 1 }
  ]

  // Regression: the Ace completer split the prefix without the dot, so after "db." it proposed nothing
  it('after a module dot proposes that module only', () => {
    const source = buildGroovyCompletionSource(() => catalog)
    const result = source(contextAt('return db.'))
    expect(result.from).toBe(7)
    expect(result.options.map(option => option.apply)).toEqual(['db.selectAll( )', 'db.selectOne( )'])
    expect(result.options[0]).toMatchObject({ type: 'method', detail: 'Query all data list' })
  })

  it('narrows a member prefix by a fuzzy match on the rest, prefix matches first', () => {
    const source = buildGroovyCompletionSource(() => catalog)
    const result = source(contextAt('db.sel'))
    expect(result.from).toBe(0)
    expect(result.options.map(option => option.apply)).toEqual(['db.selectAll( )', 'db.selectOne( )'])
    const one = source(contextAt('return db.selectO'))
    expect(one.options.map(option => option.apply)).toEqual(['db.selectOne( )'])
    // a subsequence still matches: slctAll for slct
    const fuzzy = source(contextAt('db.slctAll'))
    expect(fuzzy.options.map(option => option.apply)).toEqual(['db.selectAll( )'])
  })

  it('proposes module methods and snippets alike without a dot, and nothing for an empty prefix', () => {
    const source = buildGroovyCompletionSource(() => catalog)
    const result = source(contextAt('fore'))
    expect(result.options.map(option => option.apply)).toEqual(['for(item in collection){\n\t\n}'])
    expect(result.options[0].type).toBe('keyword')
    expect(source(contextAt('return '))).toBeNull()
    expect(source(contextAt(''))).toBeNull()
  })

  it('reads the catalog the page set, at call time', () => {
    const ctx = editor()
    const source = buildGroovyCompletionSource(() => ctx.keywordHints)
    expect(source(contextAt('db.'))).toBeNull()
    view.methods.setTableHints.call(ctx, catalog)
    expect(source(contextAt('db.')).options).toHaveLength(2)
    // the page's list is copied: a later mutation of it does not reach the editor
    catalog.push({ meta: 'x', caption: 'db.extra( )', value: 'db.extra( )' })
    expect(source(contextAt('db.')).options).toHaveLength(2)
    catalog.pop()
  })

  it('splits a dotted prefix and nothing else', () => {
    expect(dottedPrefixBefore('return db.sel')).toBe('db.sel')
    expect(dottedPrefixBefore('db.')).toBe('db.')
    expect(dottedPrefixBefore('return rows')).toBe('rows')
    expect(dottedPrefixBefore('return ')).toBe('')
  })

  it('resetEditor hands the script to the page unchanged and queryContent reads it back', () => {
    const ctx = editor()
    view.methods.resetEditor.call(ctx, 'println 1')
    expect(ctx.value).toBe('println 1')
    expect(view.methods.queryContent.call(ctx)).toEqual(['println 1'])
    expect(view.data.call({ keywordHints: [] }).completionSource).toBeTypeOf('function')
  })
})
