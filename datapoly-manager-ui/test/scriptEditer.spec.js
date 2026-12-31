// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'

const view = loadViewOptions('../../src/components/codeEditer/scriptEditer.vue')

// brace is loaded through the global `ace`: a stand-in records what the editor registers
let langTools
let nativeAce
beforeEach(() => {
  langTools = { addCompleter: vi.fn() }
  nativeAce = globalThis.ace
  globalThis.ace = { define: vi.fn(), acequire: vi.fn(() => langTools) }
})
afterEach(() => {
  globalThis.ace = nativeAce
})

function editor () {
  const ctx = Object.assign({}, view.data(), view.methods)
  view.methods.editorInit.call(ctx, { setValue: vi.fn() })
  return ctx
}

describe('scriptEditer: the completion source', () => {
  // Regression: every mount and every setTableHints call pushed another completer into ace’s
  // list (which has no removal API), each closed over the hints of its own day
  it('registers one completer when the editor is created; setTableHints only replaces the data', () => {
    const ctx = editor()
    expect(langTools.addCompleter).toHaveBeenCalledTimes(1)
    const completer = langTools.addCompleter.mock.calls[0][0]

    for (let round = 0; round < 3; round++) {
      view.methods.setTableHints.call(ctx, [{ name: 'hint-' + round }])
    }
    expect(langTools.addCompleter).toHaveBeenCalledTimes(1)

    // the one completer answers with whatever the latest hints are
    const answer = vi.fn()
    completer.getCompletions(ctx.editor, null, null, 'h', answer)
    expect(answer).toHaveBeenCalledWith(null, [{ name: 'hint-2' }])
    // nothing to propose before the user typed anything
    completer.getCompletions(ctx.editor, null, null, '', answer)
    expect(answer).toHaveBeenLastCalledWith(null, [])
  })

  // Regression: ace keeps every completer for the life of the page, so after the SCRIPT page had
  // been entered N times N completers answered each request — every hint came in N copies
  it('answers only its own editor: a request of another editor instance gets an empty list', () => {
    const first = editor()
    const second = editor()
    expect(langTools.addCompleter).toHaveBeenCalledTimes(2)
    const ofFirst = langTools.addCompleter.mock.calls[0][0]
    const ofSecond = langTools.addCompleter.mock.calls[1][0]
    view.methods.setTableHints.call(first, [{ name: 'of-first' }])
    view.methods.setTableHints.call(second, [{ name: 'of-second' }])

    const answer = vi.fn()
    // the first completer sees the request made in the second editor: nothing to propose
    ofFirst.getCompletions(second.editor, null, null, 'o', answer)
    expect(answer).toHaveBeenLastCalledWith(null, [])
    // the second editor is answered once, by the completer of its own instance
    ofSecond.getCompletions(second.editor, null, null, 'o', answer)
    expect(answer).toHaveBeenLastCalledWith(null, [{ name: 'of-second' }])

    // and the first editor keeps its own completer, with its own hints
    ofFirst.getCompletions(first.editor, null, null, 'o', answer)
    expect(answer).toHaveBeenLastCalledWith(null, [{ name: 'of-first' }])
  })

  it('does not print the script to the console when it is reset', () => {
    const log = vi.spyOn(console, 'log').mockImplementation(() => {})
    try {
      const ctx = editor()
      view.methods.resetEditor.call(ctx, 'println 1')
      expect(ctx.editor.setValue).toHaveBeenCalledWith('println 1')
      expect(log).not.toHaveBeenCalled()
    } finally {
      log.mockRestore()
    }
  })
})
