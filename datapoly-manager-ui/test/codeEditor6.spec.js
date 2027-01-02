// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { createRequire } from 'node:module'
import { loadComponent, Vue, tick } from './helpers/loadComponent'

// the same CommonJS build the component loads: a facet read through another instance sees nothing
const { foldable } = createRequire(import.meta.url)('@codemirror/language')

const CodeEditor6 = loadComponent('../../src/components/codeEditer/CodeEditor6.vue')

// the page's use: v-model on the wrapper, a height, and the editor's own extensions
function mountWith (props) {
  const onInput = vi.fn()
  const onZoomOff = vi.fn()
  const Parent = Vue.extend({
    data: () => ({
      text: props.value || '',
      height: props.height || 300,
      language: props.language || 'groovy',
      zoomed: !!props.zoomed
    }),
    render (h) {
      return h(CodeEditor6, {
        ref: 'editor',
        props: { value: this.text, height: this.height, language: this.language, zoomed: this.zoomed },
        on: {
          input: next => { onInput(next); this.text = next },
          'zoom-off': () => { onZoomOff(); this.zoomed = false }
        }
      })
    }
  })
  const parent = new Parent().$mount()
  return { parent, editor: parent.$refs.editor, onInput, onZoomOff }
}

const docOf = editor => editor.getView().state.doc.toString()
const contentOf = editor => parent => parent

describe('CodeEditor6: the Vue 2 wrapper around CodeMirror 6', () => {
  it('mounts with the value as the document and highlights it', () => {
    const mounted = mountWith({ value: "def x = 'a'" })
    expect(docOf(mounted.editor)).toBe("def x = 'a'")
    const content = mounted.editor.$el.querySelector('.cm-content')
    expect(content).not.toBeNull()
    expect(content.textContent).toBe("def x = 'a'")
    // the darcula highlight style put token classes on the line
    expect(content.querySelectorAll('.cm-line span[class]').length).toBeGreaterThan(0)
    expect(mounted.editor.$el.style.height).toBe('300px')
    mounted.parent.$destroy()
  })

  it('emits input with the document when the user types', () => {
    const mounted = mountWith({ value: 'return 1' })
    const view = mounted.editor.getView()
    view.dispatch({ changes: { from: 8, insert: ' + 1' } })
    expect(mounted.onInput).toHaveBeenCalledWith('return 1 + 1')
    expect(mounted.parent.text).toBe('return 1 + 1')
    mounted.parent.$destroy()
  })

  // Regression: a document written by the page (resetEditor, a version switch) is not typing:
  // emitting input for it sent the page's own text back to the page and re-armed the change detection
  it('a value pushed from outside replaces the document without emitting input', async () => {
    const mounted = mountWith({ value: 'old' })
    mounted.parent.text = 'new'
    await tick()
    expect(docOf(mounted.editor)).toBe('new')
    expect(mounted.onInput).not.toHaveBeenCalled()
    // the same text again is not a change: the document is left alone
    mounted.parent.text = 'new'
    await tick()
    expect(mounted.onInput).not.toHaveBeenCalled()
    mounted.parent.$destroy()
  })

  it('setContent replaces the whole document without emitting input', () => {
    const mounted = mountWith({ value: 'old' })
    mounted.editor.setContent('println 1')
    expect(docOf(mounted.editor)).toBe('println 1')
    expect(mounted.onInput).not.toHaveBeenCalled()
    mounted.editor.setContent(null)
    expect(docOf(mounted.editor)).toBe('')
    mounted.parent.$destroy()
  })

  it('insert replaces the selection and puts the cursor after the text', () => {
    const mounted = mountWith({ value: 'return PLACEHOLDER' })
    const view = mounted.editor.getView()
    view.dispatch({ selection: { anchor: 7, head: 18 } })
    mounted.editor.insert('<if test=""></if>')
    expect(docOf(mounted.editor)).toBe('return <if test=""></if>')
    expect(view.state.selection.main.head).toBe(24)
    expect(mounted.onInput).toHaveBeenCalledWith('return <if test=""></if>')
    mounted.parent.$destroy()
  })

  it('switches the language without losing the document', async () => {
    const mounted = mountWith({ value: 'select 1', language: 'sql' })
    expect(mounted.editor.$el.querySelector('.cm-content').textContent).toBe('select 1')
    mounted.parent.language = 'graphql'
    await tick()
    expect(docOf(mounted.editor)).toBe('select 1')
    mounted.parent.language = 'groovy'
    await tick()
    expect(docOf(mounted.editor)).toBe('select 1')
    mounted.parent.$destroy()
  })

  // 放大: the zoom layout goes in and out through a Compartment — the editor, its document and its
  // extensions stay; Escape is the way back, and only while zoomed
  it('the zoomed layout is switched by the zoomed prop, and Escape gives the zoom back to the page', async () => {
    const mounted = mountWith({ value: 'return 1', zoomed: true })
    expect(mounted.editor.$el.classList.contains('code-editor-6-zoomed')).toBe(true)
    mounted.editor.getView().contentDOM.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    expect(mounted.onZoomOff).toHaveBeenCalledTimes(1)
    // the page answers zoom-off by clearing the prop: same editor, same document, no zoom class
    mounted.parent.zoomed = false
    await tick()
    expect(mounted.editor.$el.classList.contains('code-editor-6-zoomed')).toBe(false)
    expect(docOf(mounted.editor)).toBe('return 1')
    mounted.editor.getView().contentDOM.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    expect(mounted.onZoomOff).toHaveBeenCalledTimes(1)
    // and back on: the compartment is reconfigured, the view is the same object
    const view = mounted.editor.getView()
    mounted.parent.zoomed = true
    await tick()
    expect(mounted.editor.getView()).toBe(view)
    expect(mounted.editor.$el.classList.contains('code-editor-6-zoomed')).toBe(true)
    mounted.parent.$destroy()
  })

  // 长脚本折叠: basicSetup installs the fold gutter; a Groovy block folds by indentation through the
  // fold service the stream language carries
  it('an indented Groovy block is foldable, a flat script is not', () => {
    const mounted = mountWith({ value: "def load = {\n    def row = db.selectOne('select 1')\n\n    return row\n}\nreturn load()" })
    const state = mounted.editor.getView().state
    const range = foldable(state, 0, 12)
    // from the end of the opening line through the blank line and the indented line before the closing brace
    expect(range).toEqual({ from: 12, to: state.doc.line(4).to })
    expect(foldable(state, state.doc.line(6).from, state.doc.line(6).to)).toBeNull()
    mounted.parent.$destroy()
  })

  it('is destroyed with its component', () => {
    const mounted = mountWith({ value: 'x' })
    mounted.parent.$destroy()
    expect(mounted.editor.getView()).toBeNull()
  })

  it('marks one line for a debug trace step, moves the mark, and clears it', () => {
    const mounted = mountWith({ value: 'def a = 1\ndef b = 2\nreturn a' })
    const editor = mounted.editor
    const markedLines = () => Array.from(editor.$el.querySelectorAll('.cm-debug-line'))
    expect(markedLines().length).toBe(0)
    expect(editor.highlightedLine()).toBe(0)

    editor.highlightLine(2)
    expect(markedLines().length).toBe(1)
    expect(markedLines()[0].textContent).toBe('def b = 2')
    expect(editor.highlightedLine()).toBe(2)

    // another line: the mark moves, one line is ever marked
    editor.highlightLine(3)
    expect(markedLines().length).toBe(1)
    expect(markedLines()[0].textContent).toBe('return a')
    expect(editor.highlightedLine()).toBe(3)

    // the mark follows the text when a line is inserted before it
    editor.getView().dispatch({ changes: { from: 0, insert: '// header\n' } })
    expect(editor.highlightedLine()).toBe(4)
    expect(markedLines()[0].textContent).toBe('return a')

    // null, 0 and a negative clear it; a line past the end marks the last one
    editor.highlightLine(null)
    expect(markedLines().length).toBe(0)
    expect(editor.highlightedLine()).toBe(0)
    editor.highlightLine(0)
    expect(markedLines().length).toBe(0)
    editor.highlightLine(99)
    expect(editor.highlightedLine()).toBe(editor.getView().state.doc.lines)
    editor.highlightLine(-1)
    expect(markedLines().length).toBe(0)
    mounted.parent.$destroy()
  })
})
