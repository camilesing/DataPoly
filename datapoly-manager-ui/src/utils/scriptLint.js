// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { linter, forceLinting, setDiagnosticsEffect } from '@codemirror/lint'
import qs from 'qs'

export const VALIDATE_URL = '/datapoly/manager/api/v1/assignment/script/validate'

/** The category of a sandbox refusal as its message names it: "Script sandbox rejected method [...]". */
export function refusalCategory (message) {
  const match = /^Script sandbox rejected (.+?) \[/.exec(message || '')
  const what = match ? match[1] : ''
  if (/^(property|identifier|field access)/.test(what)) {
    return 'property'
  }
  if (/^(type|receiver type|cast)/.test(what)) {
    return 'type'
  }
  if (/^(method|dynamic method name|method pointer)/.test(what)) {
    return 'method'
  }
  return 'other'
}

/** The allowed spelling for what the sandbox refused, in the page's language. */
export function sandboxHintFor (message, t) {
  const key = {
    property: 'common2.lintSandboxProperty',
    type: 'common2.lintSandboxType',
    method: 'common2.lintSandboxMethod'
  }[refusalCategory(message)]
  return key ? t(key) : t('common2.lintSandboxOther')
}

/** Offsets of every line of a text: where a 1-based line and column lands in the document. */
export function lineOffsets (text) {
  const offsets = []
  let at = 0
  for (const line of text.split('\n')) {
    offsets.push(at)
    at += line.length + 1
  }
  return offsets
}

/**
 * A verdict's diagnostic as a CodeMirror 6 diagnostic. The editor counts lines and columns from 1;
 * a diagnostic without a position (the import allowlist names the import, not the line) sits at the
 * start of the document. A sandbox refusal is a warning with the allowed spelling appended — the
 * script will not run, but the fix is a different spelling, not a syntax error.
 */
export function toDiagnostic (item, text, t) {
  const offsets = lineOffsets(text)
  const line = item.line > 0 && item.line <= offsets.length ? item.line : 0
  const column = item.column > 0 ? item.column : 0
  let from = 0
  let to = 0
  if (line && column) {
    from = offsets[line - 1] + column - 1
    // the refused expression: a word with its dots, at least one character
    const word = /[\w$]+(?:\.[\w$]+)*/.exec(text.slice(from))
    to = from + (word ? word[0].length : 1)
  }
  const sandbox = !!item.sandbox
  return {
    from,
    to,
    severity: sandbox ? 'warning' : 'error',
    message: sandbox ? (item.message + '\n' + sandboxHintFor(item.message, t)) : item.message,
    source: sandbox ? 'sandbox' : 'groovy'
  }
}

export function diagnosticsFrom (verdict, text, t) {
  if (!verdict || verdict.ok || !Array.isArray(verdict.diagnostics)) {
    return []
  }
  return verdict.diagnostics.map(item => toDiagnostic(item, text, t))
}

/**
 * The lint extension of the script editor: the document goes to POST {V1}/assignment/script/validate
 * (compiled under the sandbox, never run) 500 ms after the typing paused, the answer comes back as
 * diagnostics; onResult hears every answer for the status line. A request that fails lints nothing.
 */
export function buildScriptLinter ({ http, url, t, onResult }) {
  return linter(buildLintSource({ http, url, t, onResult }), { delay: 500 })
}

/** The lint source on its own: the editor's linter runs it, a test calls it. */
export function buildLintSource ({ http, url, t, onResult }) {
  return async view => {
    const script = view.state.doc.toString()
    if (!script.trim()) {
      if (onResult) {
        onResult({ ok: true, count: 0, empty: true })
      }
      return []
    }
    try {
      const res = await http({ method: 'POST', url: url || VALIDATE_URL, data: qs.stringify({ script }) })
      if (!res || !res.data || 0 !== res.data.code) {
        return []
      }
      const diagnostics = diagnosticsFrom(res.data.data, script, t)
      if (onResult) {
        onResult({ ok: diagnostics.every(d => d.severity !== 'error'), count: diagnostics.length, empty: false })
      }
      return diagnostics
    } catch (error) {
      return []
    }
  }
}

/** Runs the linter now: the Validate button and Cmd/Ctrl-S, instead of waiting for the pause. */
export function validateNow (view) {
  if (view) {
    forceLinting(view)
  }
}

/**
 * A run-time failure as a CodeMirror 6 diagnostic: the debug run answers the line the script failed on
 * (the first frame of the script's own class in the failure's stack; a closure's frame counts) and the
 * exception's text. Marked as an error with the source "runtime", so it reads apart from the compile
 * diagnostics. A failure with no script line (it came out of a module the script called) marks nothing.
 */
export function runtimeDiagnostic (errorLine, message, text) {
  const line = Number(errorLine)
  if (!(line > 0)) {
    return null
  }
  const offsets = lineOffsets(text || '')
  const index = Math.min(line, offsets.length) - 1
  const lineText = (text || '').split('\n')[index] || ''
  return {
    from: offsets[index],
    to: offsets[index] + Math.max(lineText.length, 1),
    severity: 'error',
    message: message || '',
    source: 'runtime'
  }
}

/**
 * Marks a run-time failure in the editor: the diagnostic goes through the lint facet, so it is drawn like a
 * compile error (underline, gutter, hover) and the next lint run replaces it. Returns the diagnostic, or
 * null when there was no line to mark.
 */
export function markRuntimeError (view, errorLine, message, text) {
  const diagnostic = runtimeDiagnostic(errorLine, message, text)
  if (!view || !diagnostic) {
    return null
  }
  view.dispatch({ effects: setDiagnosticsEffect.of([diagnostic]) })
  return diagnostic
}
