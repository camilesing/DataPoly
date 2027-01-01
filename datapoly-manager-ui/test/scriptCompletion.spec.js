// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import {
  buildGroovyCompletionSource, dottedPrefixBefore, matchScore, methodSignature, normalizeCatalog
} from '../src/utils/scriptCompletion'

const CATALOG = {
  items: [
    { meta: 'foreach', caption: 'foreach', value: 'for(item in collection){\n\t\n}', score: 1 },
    { meta: 'comment.db.selectAll', caption: 'db.selectAll(String sqlOrXml)', value: 'db.selectAll( )', score: 1 },
    { meta: 'comment.db.selectOne', caption: 'db.selectOne(String sqlOrXml)', value: 'db.selectOne( )', score: 1 }
  ],
  snippets: [{ meta: 'foreach', caption: 'foreach', value: 'for(item in collection){\n\t\n}', score: 1 }],
  modules: [
    {
      name: 'db',
      methods: [
        { name: 'selectAll', doc: 'Query all data list', returns: 'List<Map<String, Object>>', params: [{ type: 'String', name: 'sqlOrXml', doc: 'sqlOrXml' }] },
        { name: 'selectOne', doc: 'Query single result', returns: 'Map<String, Object>', params: [{ type: 'String', name: 'sqlOrXml' }] },
        { name: 'beginTx', doc: 'Begin transaction', returns: 'TxVarModule', params: [] }
      ]
    },
    { name: 'tx', methods: [{ name: 'commit', doc: 'Commit transaction', returns: 'void', params: [] }] }
  ]
}

/** A completion context stand-in: the document and the cursor, as the source uses them. */
function contextAt (text, pos) {
  return { state: { doc: { sliceString: (from, to) => text.slice(from, to) } }, pos: pos === undefined ? text.length : pos }
}

const source = buildGroovyCompletionSource(() => CATALOG)

describe('scriptCompletion: the prefix', () => {
  it('splits a dotted prefix and nothing else', () => {
    expect(dottedPrefixBefore('return db.sel')).toBe('db.sel')
    expect(dottedPrefixBefore('db.')).toBe('db.')
    expect(dottedPrefixBefore('return rows')).toBe('rows')
    expect(dottedPrefixBefore('return ')).toBe('')
    expect(dottedPrefixBefore('')).toBe('')
  })

  it('ranks a prefix match over a word start over a subsequence', () => {
    expect(matchScore('selectAll', 'sel')).toBe(3)
    expect(matchScore('selectAll', 'All')).toBe(2)
    expect(matchScore('selectAll', 'sA')).toBe(1)
    expect(matchScore('selectAll', 'xyz')).toBe(0)
    expect(matchScore('selectAll', '')).toBe(1)
  })

  it('normalizes an older plain array into the flat list alone', () => {
    expect(normalizeCatalog([{ value: 'x' }])).toEqual({ items: [{ value: 'x' }], modules: [], snippets: [] })
    expect(normalizeCatalog(null)).toEqual({ items: [], modules: [], snippets: [] })
    expect(normalizeCatalog(CATALOG)).toEqual(CATALOG)
  })

  it('writes a signature with its parameters and return type', () => {
    expect(methodSignature(CATALOG.modules[0], CATALOG.modules[0].methods[0]))
      .toBe('db.selectAll(String sqlOrXml) -> List<Map<String, Object>>')
  })
})

describe('scriptCompletion: after a module dot', () => {
  it('proposes only that module\'s methods, from after the dot, with return type, doc and signature', () => {
    const result = source(contextAt('def tx = db.'))
    expect(result.from).toBe(12)
    expect(result.options.map(option => option.label)).toEqual(['selectAll', 'selectOne', 'beginTx'])
    const selectAll = result.options[0]
    expect(selectAll.type).toBe('method')
    expect(selectAll.detail).toBe('List<Map<String, Object>>')
    expect(selectAll.info).toContain('db.selectAll(String sqlOrXml) -> List<Map<String, Object>>')
    expect(selectAll.info).toContain('Query all data list')
  })

  it('narrows by a fuzzy match and sorts the common methods ahead', () => {
    const result = source(contextAt('db.sel'))
    expect(result.from).toBe(3)
    expect(result.options.map(option => option.label)).toEqual(['selectAll', 'selectOne'])
    // both are common and both prefix-match: the boost is the same, the order is the module's
    expect(result.options[0].boost).toBe(result.options[1].boost)
    const txDot = source(contextAt('tx.c'))
    expect(txDot.options.map(option => option.label)).toEqual(['commit'])
    expect(source(contextAt('db.nothing'))).toBeNull()
  })

  it('applies a method with the cursor inside its parentheses, leaving the module name', () => {
    const dispatched = []
    const view = { dispatch: spec => dispatched.push(spec) }
    const option = source(contextAt('db.selectO')).options[0]
    option.apply(view, option, 3, 10)
    expect(dispatched[0].changes).toEqual({ from: 3, to: 10, insert: 'selectOne()' })
    expect(dispatched[0].selection.anchor).toBe(13)
  })

  it('answers nothing for an unknown module', () => {
    expect(source(contextAt('nope.'))).toBeNull()
  })
})

describe('scriptCompletion: without a dot', () => {
  it('proposes module names ahead of the flat list, and the snippets', () => {
    const result = source(contextAt('d'))
    expect(result.from).toBe(0)
    const labels = result.options.map(option => option.label)
    expect(labels.slice(0, 1)).toEqual(['db'])
    expect(result.options[0].type).toBe('module')
    expect(result.options[0].info).toContain('db.selectOne(String sqlOrXml)')
    expect(labels).toContain('db.selectAll(String sqlOrXml)')
    const snippet = source(contextAt('fore'))
    expect(snippet.options.map(option => option.apply)).toEqual(['for(item in collection){\n\t\n}'])
    expect(snippet.options[0].type).toBe('keyword')
  })

  it('answers nothing for an empty prefix', () => {
    expect(source(contextAt('return '))).toBeNull()
    expect(source(contextAt(''))).toBeNull()
  })
})

describe('scriptCompletion: the flat list alone (an older answer)', () => {
  const flat = buildGroovyCompletionSource(() => CATALOG.items)

  // Regression: the Ace completer split the prefix without the dot, so after "db." it proposed nothing
  it('narrows to the module\'s templates after its dot and replaces the whole prefix', () => {
    const result = flat(contextAt('return db.'))
    expect(result.from).toBe(7)
    expect(result.options.map(option => option.apply)).toEqual(['db.selectAll( )', 'db.selectOne( )'])
  })

  it('reads the catalog at call time', () => {
    let data = []
    const live = buildGroovyCompletionSource(() => data)
    expect(live(contextAt('db.'))).toBeNull()
    data = CATALOG.items
    expect(live(contextAt('db.')).options).toHaveLength(2)
  })
})
