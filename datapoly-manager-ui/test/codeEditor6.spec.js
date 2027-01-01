// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { loadComponent, Vue, tick } from './helpers/loadComponent'

const CodeEditor6 = loadComponent('../../src/components/codeEditer/CodeEditor6.vue')

// the page's use: v-model on the wrapper, a height, and the editor's own extensions
function mountWith (props) {
  const onInput = vi.fn()
  const Parent = Vue.extend({
    data: () => ({ text: props.value || '', height: props.height || 300, language: props.language || 'groovy' }),
    render (h) {
      return h(CodeEditor6, {
        ref: 'editor',
        props: { value: this.text, height: this.height, language: this.language },
        on: { input: next => { onInput(next); this.text = next } }
      })
    }
  })
  const parent = new Parent().$mount()
  return { parent, editor: parent.$refs.editor, onInput }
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

  it('is destroyed with its component', () => {
    const mounted = mountWith({ value: 'x' })
    mounted.parent.$destroy()
    expect(mounted.editor.getView()).toBeNull()
  })
})
