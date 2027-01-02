// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { normalizeCatalog, functionSignature, functionInfo, buildGroovyCompletionSource, hoverInfoFor, hoverTargetAt } from '../src/utils/scriptCompletion'

const functions = [
  { id: 7, name: 'double', description: 'doubles its argument', returns: 'Integer', parameters: [{ name: 'n', type: 'LONG', required: true }] },
  { id: 8, name: 'greet', returns: 'String', parameters: [{ name: 'who', type: 'STRING', required: true }, { name: 'times', type: 'LONG', required: false, defaultValue: '2' }] }
]
const catalog = { items: [], modules: [{ name: 'fn', methods: [] }, { name: 'db', methods: [] }], chains: [], functions }

describe('scriptCompletion: the shared functions (D5)', () => {
  it('carries functions in the catalog, empty for an older answer', () => {
    expect(normalizeCatalog(catalog).functions).toBe(functions)
    expect(normalizeCatalog({ items: [], modules: [] }).functions).toEqual([])
    expect(normalizeCatalog([]).functions).toEqual([])
  })

  it('renders the signature with required and optional parameters and the doc with the link', () => {
    expect(functionSignature(functions[0])).toBe('fn.double(LONG n) -> Integer')
    expect(functionSignature(functions[1])).toBe("fn.greet(STRING who, [LONG times = '2']) -> String")
    const info = functionInfo(functions[0])
    expect(info).toContain('fn.double(LONG n) -> Integer')
    expect(info).toContain('doubles its argument')
    expect(info).toContain('#open:/interface/function/detail?id=7')
    expect(functionInfo({ name: 'bare' })).toBe('fn.bare()')
  })

  it('fn. proposes the functions, the cursor inside the parentheses', async () => {
    const source = buildGroovyCompletionSource(() => catalog)
    const run = (doc, pos) => source({ state: { doc: { toString: () => doc, sliceString: (f, t) => doc.slice(f, t) }, pos }, pos })
    const all = run('return fn.', 10)
    expect(all.from).toBe(10)
    expect(all.options.map(o => o.label)).toEqual(['double', 'greet'])
    expect(all.options[0].type).toBe('function')
    expect(all.options[0].info).toContain('fn.double(')
    const narrowed = run('return fn.do', 12)
    expect(narrowed.options.map(o => o.label)).toEqual(['double'])
    expect(narrowed.from).toBe(10)
    const view = { dispatch: vi.fn() }
    narrowed.options[0].apply(view, narrowed.options[0], 10, 12)
    expect(view.dispatch).toHaveBeenCalledWith({ changes: { from: 10, to: 12, insert: 'double()' }, selection: { anchor: 17 }, scrollIntoView: true })
    // another module is untouched
    expect(run('db.', 3)).toBeNull()
  })

  it('the hover on fn.name( shows the signature and the link', () => {
    const target = hoverTargetAt('def x = fn.double(3)', 14)
    expect(target.kind).toBe('member')
    expect(hoverInfoFor(target, catalog)).toContain('fn.double(LONG n) -> Integer')
    expect(hoverInfoFor(target, catalog)).toContain('open: /interface/function/detail?id=7')
    // an unknown fn member: the module's own (empty) method list, as for any module's unknown member
    expect(hoverInfoFor(hoverTargetAt('fn.nope(1)', 6), catalog)).toBe('')
  })
})
