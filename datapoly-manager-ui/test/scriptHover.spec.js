// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { hoverTargetAt, methodMarkdown, classMarkdown, hoverInfoFor, buildGroovyHover, forgetClassLookups } from '../src/utils/scriptCompletion'

const catalog = {
  items: [],
  modules: [{ name: 'db', methods: [
    { name: 'selectAll', params: [{ type: 'String', name: 'sqlOrXml' }], returns: 'List<Map<String, Object>>', doc: 'Query all data list' },
    { name: 'table', params: [{ type: 'String', name: 'table' }], returns: 'DbTable', doc: 'The single-table chain' }
  ] }],
  chains: [
    { name: 'DbWhere', methods: [{ name: 'eq', params: [{ type: 'String', name: 'column' }, { type: 'Object', name: 'value' }], returns: 'DbWhere', doc: 'column = value' }] },
    { name: 'DbTable', methods: [{ name: 'selectOne', params: [], returns: 'Map<String, Object>', doc: 'The first matching row' }] }
  ]
}

describe('scriptCompletion: the hover (C2)', () => {
  beforeEach(() => forgetClassLookups())

  it('finds what the cursor is on: a module call, a chain method, a class name, or nothing', () => {
    expect(hoverTargetAt("db.selectAll('x')", 8)).toEqual({ kind: 'member', receiver: 'db', name: 'selectAll', from: 3, to: 12, line: "db.selectAll('x')" })
    expect(hoverTargetAt("db.selectAll('x')", 12).name).toBe('selectAll')
    expect(hoverTargetAt("db.selectAll('x')", 13)).toBeNull()
    expect(hoverTargetAt("db.table('t').where().eq('a', 1)", 24)).toEqual({ kind: 'member', receiver: ')', name: 'eq', from: 22, to: 24, line: "db.table('t').where().eq('a', 1)" })
    expect(hoverTargetAt('def p = new BigDecimal(1)', 15)).toEqual({ kind: 'class', name: 'BigDecimal', from: 12, to: 22, line: 'def p = new BigDecimal(1)' })
    expect(hoverTargetAt('return db', 8)).toEqual({ kind: 'name', name: 'db', from: 7, to: 9, line: 'return db' })
    expect(hoverTargetAt('return x', 7)).toEqual({ kind: 'name', name: 'x', from: 7, to: 8, line: 'return x' })
    expect(hoverTargetAt('', 0)).toBeNull()
    expect(hoverTargetAt('abc', 9)).toBeNull()
    // the second line's positions are document positions
    const two = ["def a = 1", "db.selectAll('x')"].join('\n')
    expect(hoverTargetAt(two, 13).from).toBe(13)
  })

  it('renders a method with its signature, return type and doc, and a class with its members', () => {
    expect(methodMarkdown('db', catalog.modules[0].methods[0])).toBe('`db.selectAll(String sqlOrXml)`  →  `List<Map<String, Object>>`\n\nQuery all data list')
    expect(methodMarkdown('DbWhere', catalog.chains[0].methods[0])).toBe('`DbWhere.eq(String column, Object value)`  →  `DbWhere`\n\ncolumn = value')
    expect(classMarkdown({
      fullName: 'java.math.BigDecimal',
      constructors: [{ signature: 'BigDecimal(String)' }],
      methods: [{ signature: 'valueOf(long) -> BigDecimal', staticMember: true }, { signature: 'add(BigDecimal) -> BigDecimal', staticMember: false }],
      fields: [{ signature: 'ONE -> BigDecimal', staticMember: true }]
    })).toBe('`java.math.BigDecimal`\n\n`BigDecimal(String)`\n`valueOf(long) -> BigDecimal  (static)`\n`add(BigDecimal) -> BigDecimal`\n`ONE -> BigDecimal  (static)`')
    expect(classMarkdown(null)).toBeNull()
    // a long class lists forty and counts the rest
    const many = { fullName: 'X', constructors: [], methods: [], fields: [] }
    for (let i = 0; i < 50; i++) {
      many.methods.push({ signature: 'm' + i + '()', staticMember: false })
    }
    expect(classMarkdown(many)).toContain('… 10 more')
  })

  it('answers the doc of a module method, of a chain method on a db.table line, of db.table itself, and nothing for a stranger', () => {
    expect(hoverInfoFor(hoverTargetAt("db.selectAll('x')", 8), catalog)).toContain('`db.selectAll(String sqlOrXml)`')
    expect(hoverInfoFor(hoverTargetAt("db.table('t').where().eq('a', 1)", 24), catalog)).toContain('`DbWhere.eq(String column, Object value)`')
    expect(hoverInfoFor(hoverTargetAt("db.table('t').selectOne()", 18), catalog, null)).toContain('`DbTable.selectOne()`')
    expect(hoverInfoFor(hoverTargetAt("db.table('t')", 6), catalog)).toContain('`db.table(String table)`')
    // a chain method off the table chain is nobody's: .eq( on its own line
    expect(hoverInfoFor(hoverTargetAt("x.eq('a', 1)", 3), catalog)).toBeNull()
    // a module's unknown method: the module's own list
    expect(hoverInfoFor(hoverTargetAt('db.nope()', 5), catalog)).toContain('db.selectAll(')
    // a bare module name: its list; a bare lowercase stranger: nothing
    expect(hoverInfoFor(hoverTargetAt('return db', 8), catalog)).toContain('db.selectAll(')
    expect(hoverInfoFor(hoverTargetAt('return x', 7), catalog)).toBeNull()
    // an older catalog without chains still answers the module methods
    expect(hoverInfoFor(hoverTargetAt("db.selectAll('x')", 8), { items: [], modules: catalog.modules, functions: [] })).toContain('`db.selectAll(')
    // a class needs the lookup's answer
    expect(hoverInfoFor(hoverTargetAt('new BigDecimal(1)', 10), catalog, { fullName: 'java.math.BigDecimal', constructors: [], methods: [], fields: [] })).toContain('`java.math.BigDecimal`')
  })

  it('is a CodeMirror hover source: a class looks the manager up once and caches, a module method does not ask', async () => {
    const http = vi.fn(() => Promise.resolve({ data: { code: 0, data: { fullName: 'java.math.BigDecimal', constructors: [], methods: [], fields: [] } } }))
    const view = doc => ({ state: { doc: { toString: () => doc } } })
    const hover = buildGroovyHover(() => catalog, { http })
    const onClass = await hover(view('new BigDecimal(1)'), 10)
    expect(onClass.pos).toEqual({ from: 4, to: 14 })
    expect(http).toHaveBeenCalledTimes(1)
    const tooltip = onClass.create()
    expect(tooltip.dom.className).toBe('cm-groovy-hover')
    expect(tooltip.dom.querySelector('code').textContent).toBe('java.math.BigDecimal')
    await hover(view('new BigDecimal(1)'), 10)
    expect(http).toHaveBeenCalledTimes(1)
    const onMethod = await hover(view("db.selectAll('x')"), 8)
    expect(http).toHaveBeenCalledTimes(1)
    expect(onMethod.pos).toEqual({ from: 3, to: 12 })
    expect(onMethod.create().dom.textContent).toContain('Query all data list')
    expect(await hover(view('return x'), 7)).toBeNull()
    expect(await hover(view('return x', 7), 99)).toBeNull()
    // without http a class shows nothing, a module method still does
    const plain = buildGroovyHover(() => catalog)
    expect(await plain(view('new BigDecimal(1)'), 10)).toBeNull()
    expect(await plain(view("db.selectAll('x')"), 8)).not.toBeNull()
  })
})
