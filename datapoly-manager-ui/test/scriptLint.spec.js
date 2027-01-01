// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import {
  buildLintSource, buildScriptLinter, diagnosticsFrom, lineOffsets, markRuntimeError, refusalCategory, runtimeDiagnostic, sandboxHintFor, toDiagnostic, VALIDATE_URL
} from '../src/utils/scriptLint'

const t = key => key
const script = 'def a = 1\nreturn System.exit(0)\nreturn \'x\'.class'

describe('scriptLint: reading a verdict', () => {
  it('names the category of a refusal from its message', () => {
    expect(refusalCategory('Script sandbox rejected property [x.class]: only ...')).toBe('property')
    expect(refusalCategory('Script sandbox rejected receiver type java.lang.System [System.exit(0)]: ...')).toBe('type')
    expect(refusalCategory('Script sandbox rejected method [\'ls\'.execute()]: ...')).toBe('method')
    expect(refusalCategory('Script sandbox rejected import [java.io.File]: ...')).toBe('other')
    expect(refusalCategory('Importing [java.io.File] is not allowed')).toBe('other')
    expect(refusalCategory(null)).toBe('other')
  })

  it('appends the allowed spelling of that category, in the page language', () => {
    expect(sandboxHintFor('Script sandbox rejected property [x.class]', t)).toBe('common2.lintSandboxProperty')
    expect(sandboxHintFor('Script sandbox rejected method [x]', t)).toBe('common2.lintSandboxMethod')
    expect(sandboxHintFor('Script sandbox rejected annotation [x]', t)).toBe('common2.lintSandboxOther')
  })

  it('maps a line and column onto the document, covering the refused expression', () => {
    expect(lineOffsets('ab\ncd\n')).toEqual([0, 3, 6])
    const warning = toDiagnostic({ line: 2, column: 8, message: 'Script sandbox rejected receiver type java.lang.System [java.lang.System.exit(0)]: only ...', sandbox: true }, script, t)
    expect(warning.from).toBe(10 + 7)
    expect(warning.to).toBe(warning.from + 'System.exit'.length)
    expect(warning.severity).toBe('warning')
    expect(warning.source).toBe('sandbox')
    expect(warning.message).toContain('Script sandbox rejected')
    expect(warning.message).toContain('common2.lintSandboxType')
  })

  it('a syntax error is an error; a diagnostic without a position sits at the start', () => {
    const error = toDiagnostic({ line: 3, column: 8, message: 'unexpected token', sandbox: false }, script, t)
    expect(error.severity).toBe('error')
    expect(error.message).toBe('unexpected token')
    const positioned = toDiagnostic({ line: 0, column: 0, message: 'Importing [java.io.File] is not allowed', sandbox: true }, script, t)
    expect(positioned).toMatchObject({ from: 0, to: 0, severity: 'warning' })
    // a line past the end of the document does not throw the offset off
    expect(toDiagnostic({ line: 99, column: 3, message: 'x', sandbox: false }, script, t)).toMatchObject({ from: 0, to: 0 })
  })

  it('an accepted verdict, or no verdict, is no diagnostic', () => {
    expect(diagnosticsFrom({ ok: true, diagnostics: [] }, script, t)).toEqual([])
    expect(diagnosticsFrom(null, script, t)).toEqual([])
    expect(diagnosticsFrom({ ok: false, diagnostics: [{ line: 2, column: 8, message: 'm', sandbox: true }] }, script, t)).toHaveLength(1)
  })
})

describe('scriptLint: the lint source', () => {
  const viewOf = text => ({ state: { doc: { toString: () => text } } })

  it('posts the script to the validate endpoint and answers its diagnostics', async () => {
    const calls = []
    const results = []
    const source = buildLintSource({
      http: config => { calls.push(config); return Promise.resolve({ data: { code: 0, data: { ok: false, diagnostics: [{ line: 1, column: 8, message: 'Script sandbox rejected method [x]', sandbox: true }] } } }) },
      t,
      onResult: result => results.push(result)
    })
    const diagnostics = await source(viewOf('return x'))
    expect(calls[0]).toMatchObject({ method: 'POST', url: VALIDATE_URL })
    expect(calls[0].data).toBe('script=return%20x')
    expect(diagnostics).toHaveLength(1)
    expect(diagnostics[0]).toMatchObject({ from: 7, severity: 'warning' })
    expect(results[0]).toEqual({ ok: true, count: 1, empty: false })
  })

  it('lints nothing for an empty script, a failing request or a non-zero code, and says so', async () => {
    const results = []
    const empty = buildLintSource({ http: () => Promise.resolve({ data: { code: 0 } }), t, onResult: r => results.push(r) })
    expect(await empty(viewOf('   '))).toEqual([])
    expect(results[0]).toEqual({ ok: true, count: 0, empty: true })

    const failing = buildLintSource({ http: () => Promise.reject(new Error('network')), t })
    expect(await failing(viewOf('return 1'))).toEqual([])
    const refused = buildLintSource({ http: () => Promise.resolve({ data: { code: 2 } }), t })
    expect(await refused(viewOf('return 1'))).toEqual([])
    // the linter extension itself is what the editor mounts: a CodeMirror extension over that source
    expect(buildScriptLinter({ http: () => Promise.resolve({ data: { code: 0 } }), t })).toBeDefined()
  })
})

describe('scriptLint: a run-time failure at a script line', () => {
  it('marks the line the backend named, as an error with the source runtime', () => {
    const text = 'def rows = [1]\nrows.each { n ->\n  throw new IllegalStateException(\'boom\')\n}\nreturn 1'
    const diagnostic = runtimeDiagnostic(3, 'java.lang.IllegalStateException: boom', text)
    expect(diagnostic).toEqual({
      from: text.indexOf('  throw'),
      to: text.indexOf('\n}', text.indexOf('  throw')),
      severity: 'error',
      message: 'java.lang.IllegalStateException: boom',
      source: 'runtime'
    })
  })

  it('marks nothing without a line, beyond the document, or without a text', () => {
    expect(runtimeDiagnostic(0, 'x', 'return 1')).toBeNull()
    expect(runtimeDiagnostic(null, 'x', 'return 1')).toBeNull()
    expect(runtimeDiagnostic(-1, 'x', 'return 1')).toBeNull()
    // a line past the end of the document: the last line, not an exception
    expect(runtimeDiagnostic(99, 'x', 'return 1').from).toBe(0)
    expect(markRuntimeError(null, 3, 'x', 'return 1')).toBeNull()
    expect(markRuntimeError({}, 0, 'x', 'return 1')).toBeNull()
  })

  it('dispatches the diagnostic through the lint facet', () => {
    const dispatched = []
    const view = { dispatch: effect => dispatched.push(effect) }
    const marked = markRuntimeError(view, 2, 'boom', 'return 1\nreturn 2')
    expect(marked.source).toBe('runtime')
    expect(dispatched.length).toBe(1)
    const effects = dispatched[0].effects
    expect(Array.isArray(effects) ? effects.length : 1).toBe(1)
  })
})
