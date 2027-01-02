// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach } from 'vitest'
import {
  buildGroovyCompletionSource,
  dottedPrefixBefore,
  matchScore,
  methodSignature,
  normalizeCatalog,
  GROOVY_KEYWORDS,
  localVariables,
  importPrefixBefore,
  splitImportPrefix,
  classNameBefore,
  paramRefBefore,
  forgetClassLookups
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
    expect(normalizeCatalog([{ value: 'x' }])).toEqual({ items: [{ value: 'x' }], modules: [], snippets: [], chains: [], functions: [] })
    expect(normalizeCatalog(null)).toEqual({ items: [], modules: [], snippets: [], chains: [], functions: [] })
    expect(normalizeCatalog(CATALOG)).toEqual(Object.assign({}, CATALOG, { chains: [], functions: [] }))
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

describe("scriptCompletion: the script's own names (C1)", () => {
  it('finds the local variables declared before the cursor, and only those', () => {
    const text = [
      'def a = 1',
      'def b, c = 2',
      'BigDecimal price = new BigDecimal(1)',
      'total = a + b',
      'for (i in [1, 2]) {',
      '  def inner = i',
      '}',
      'for (String s : names) {',
      '}',
      'rows.each { row ->',
      '  def mapped = row.x',
      '}',
      'def sum = [1, 2].inject { acc, n -> acc + n }',
      'a.b = 1',
      'obj.prop = 2',
      'if (x == 1) {',
      '  flag = true',
      '}'
    ].join('\n')
    const names = localVariables(text)
    expect(names).toEqual(expect.arrayContaining(['a', 'b', 'c', 'price', 'total', 'i', 'inner', 's', 'row', 'mapped', 'sum', 'acc', 'n', 'flag']))
    expect(names).not.toContain('x')
    expect(names).not.toContain('obj')
    expect(names).not.toContain('prop')
    // a name declared after the cursor does not exist yet
    expect(localVariables('def before = 1')).toEqual(['before'])
    // keywords and 'it' are never variables
    expect(localVariables('if (ok) { def x = 1 }')).toEqual(expect.arrayContaining(['x']))
    for (const name of localVariables(text)) {
      expect(GROOVY_KEYWORDS).not.toContain(name)
    }
  })

  it("knows Groovy's keywords apart from the snippets", () => {
    expect(GROOVY_KEYWORDS).toEqual(expect.arrayContaining(['def', 'return', 'if', 'else', 'for', 'in', 'try', 'catch', 'finally', 'new', 'import', 'instanceof', 'throw']))
    expect(GROOVY_KEYWORDS).not.toContain('foreach')
  })

  it('reads an import prefix, a class receiver and a #{ parameter reference before the cursor', () => {
    expect(importPrefixBefore('import java.u')).toBe('java.u')
    expect(importPrefixBefore('import static java.math.B')).toBe('java.math.B')
    expect(importPrefixBefore('import ')).toBe('')
    expect(importPrefixBefore('return x')).toBeNull()
    expect(splitImportPrefix('java.util.Ar')).toEqual(['java.util', 'Ar'])
    expect(splitImportPrefix('jav')).toEqual(['', 'jav'])
    expect(classNameBefore('return Math.ma')).toEqual({ name: 'Math', typed: 'ma' })
    // a constructor call has no dot: not a member lookup (the hover shows the constructors, C2)
    expect(classNameBefore('new BigDecimal(')).toBeNull()
    // a qualified receiver resolves from its class segment (the catalog resolves the simple name)
    expect(classNameBefore('def x = java.math.BigDecimal.val')).toEqual({ name: 'BigDecimal', typed: 'val' })
    expect(classNameBefore('db.selectAll')).toBeNull()
    expect(paramRefBefore("db.selectAll('select * from t where id = #{id")).toBe('id')
    expect(paramRefBefore("db.selectAll('select * from t where id = #{")).toBe('')
    expect(paramRefBefore("db.selectAll('select * from t where id = #{id}')")).toBeNull()
    expect(paramRefBefore('return #')).toBeNull()
  })
})

describe('scriptCompletion: the class lookups through the manager', () => {
  const fakeHttp = (packages, classes) => vi.fn(request => {
    if (/script\/classes/.test(request.url)) {
      const pkg = decodeURIComponent(request.url.split('package=')[1] || '')
      return Promise.resolve({ data: { code: 0, data: (packages[pkg] || []).map(name => ({ name, fullName: pkg + '.' + name })) } })
    }
    const name = decodeURIComponent(request.url.split('name=')[1] || '')
    const doc = classes[name]
    return Promise.resolve(doc ? { data: { code: 0, data: doc } } : { data: { code: 1, message: 'nope' } })
  })

  const run = (source, doc, pos) => {
    const state = { doc: { toString: () => doc, sliceString: (from, to) => doc.slice(from, to) }, pos }
    return source({ state, pos })
  }

  beforeEach(() => forgetClassLookups())

  it("proposes the allowed packages after 'import ', and a package's classes after its dot", async () => {
    const http = fakeHttp({ 'java.util': ['ArrayList', 'Arrays', 'HashMap'] }, {})
    const source = buildGroovyCompletionSource(() => ({ items: [], modules: [] }), { http })
    const roots = await run(source, 'import java.u', 13)
    expect(roots.options.map(o => o.label)).toEqual(['java.util', 'java.util.regex', 'java.util.stream', 'java.util.function'])
    // choosing a package replaces the typed 'u' alone: 'import java.' stays
    expect(roots.from).toBe(12)
    const classes = await run(source, 'import java.util.Ar', 19)
    expect(classes.from).toBe(17)
    // 'import java.util.' alone lists every class of the package
    const every = await run(source, 'import java.util.', 18)
    expect(every.options.map(o => o.label)).toEqual(['ArrayList', 'Arrays', 'HashMap'])
    expect(classes.options.map(o => o.label)).toEqual(['ArrayList', 'Arrays'])
    expect(classes.options[0].type).toBe('class')
    expect(classes.options[0].info).toBe('java.util.ArrayList')
    // a package the sandbox does not allow: the manager refuses, nothing is proposed
    const refused = await run(source, 'import java.io.Fi', 16)
    expect(refused).toBeNull()
  })

  it("proposes a class's public members after 'TypeName.' with their signature, cursor inside a call", async () => {
    const http = fakeHttp({}, {
      Math: { fullName: 'java.lang.Math', constructors: [], fields: [{ kind: 'static field', name: 'PI', signature: 'PI -> double', returnType: 'double', staticMember: true }], methods: [
        { kind: 'static method', name: 'abs', signature: 'abs(int) -> int', returnType: 'int', staticMember: true },
        { kind: 'static method', name: 'max', signature: 'max(int, int) -> int', returnType: 'int', staticMember: true }
      ] }
    })
    const source = buildGroovyCompletionSource(() => ({ items: [], modules: [] }), { http })
    const mathDoc = 'return Math.m'
    const math = await run(source, mathDoc, mathDoc.length)
    // only the typed 'm' is replaced
    expect(math.from).toBe(mathDoc.length - 1)
    expect(math.options.map(o => o.label)).toEqual(['max'])
    expect(math.options[0].info).toBe('max(int, int) -> int (static)')
    const view = { dispatch: vi.fn() }
    math.options[0].apply(view, math.options[0], math.from, mathDoc.length)
    expect(view.dispatch).toHaveBeenCalledWith({ changes: { from: math.from, to: mathDoc.length, insert: 'max()' }, selection: { anchor: math.from + 4 }, scrollIntoView: true })
    const all = await run(source, 'Math.', 5)
    expect(all.options.map(o => o.label).sort()).toEqual(['PI', 'abs', 'max'])
    // the second ask reads the cache: one request per class
    expect(http.mock.calls.filter(c => /class\?name=Math/.test(c[0].url)).length).toBe(1)
    // a class the sandbox refuses: nothing
    const refused = await run(source, 'System.e', 9)
    expect(refused).toBeNull()
    // without http the class completion is off: a module lookup as before, or nothing
    const plain = buildGroovyCompletionSource(() => ({ items: [], modules: [] }))
    expect(await run(plain, 'Math.m', 7)).toBeNull()
  })

  it('proposes the input parameters after "#{", in the declaration order', async () => {
    const source = buildGroovyCompletionSource(() => ({ items: [], modules: [] }), { http: fakeHttp({}, {}), paramNames: () => ['id', 'name', 'minPrice'] })
    const doc = "db.selectAll('select * from t where id = #{i"
    const result = await run(source, doc, doc.length)
    expect(result.from).toBe(doc.length - 1)
    // 'i' is a prefix of id and a subsequence of minPrice: id ranks first
    expect(result.options.map(o => o.label)).toEqual(['id', 'minPrice'])
    expect(result.options[0].boost).toBeGreaterThan(result.options[1].boost)
    const doc2 = "db.selectAll('select * from t where id = #{"
    const all = await run(source, doc2, doc2.length)
    expect(all.options.map(o => o.label)).toEqual(['id', 'name', 'minPrice'])
    expect(all.options[0].type).toBe('variable')
  })

  it("puts the script's own variables ahead of the modules and keywords for a bare word", () => {
    const catalog = { items: [{ caption: 'ifelse', value: 'if( ){\n\t\n}else{\n\t\n}', meta: 'if' }], modules: [{ name: 'db', methods: [] }, { name: 'cache', methods: [] }] }
    const source = buildGroovyCompletionSource(() => catalog, { http: fakeHttp({}, {}) })
    // 'to' is a prefix of the script's 'total' and of no keyword: the variable wins
    const doc = ['def total = 1', 'to'].join('\n')
    const result = run(source, doc, doc.length)
    expect(result.options.map(o => o.label)).toEqual(['total'])
    expect(result.options[0].type).toBe('variable')
    const doc2 = ['def count = 0', 'c'].join('\n')
    const result2 = run(source, doc2, doc2.length)
    expect(result2.options.map(o => o.label)).toEqual(['count', 'cache', 'case', 'catch', 'class', 'const', 'continue'])
    // 'db.s' still proposes the module\'s members; a lowercase receiver that is no module proposes nothing
    expect(run(source, 'db.s', 4)).toBeNull()
    expect(run(source, 'def x = 1\nx.', 13)).toBeNull()
  })
})
