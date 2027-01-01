<template>
  <div ref="host"
       class="code-editor-6"
       :class="{ 'code-editor-6-zoomed': zoomed }"
       :style="{ height: height + 'px' }"></div>
</template>

<script>
// A Vue 2 wrapper around a CodeMirror 6 EditorView (the published CodeMirror-Vue integration only supports Vue 3).
// Everything the three editors share lives here: the setup, the Tab/Enter keys, the darcula
// look and the language; an editor passes what is its own through `extensions`.
import { EditorView, keymap } from '@codemirror/view'
import { Compartment, EditorState } from '@codemirror/state'
import { basicSetup } from 'codemirror'
import { acceptCompletion } from '@codemirror/autocomplete'
import { indentWithTab } from '@codemirror/commands'
import { languageExtension } from './languages/index.js'
import { darcula, zoomLayout } from './languages/theme.js'

export default {
  name: 'CodeEditor6',
  props: {
    value: {
      type: String,
      default: ''
    },
    // sql | groovy | graphql, or a language extension built by the editor (sqlLanguage with its schema)
    language: {
      type: [String, Object],
      default: 'groovy'
    },
    height: {
      type: Number,
      default: 300
    },
    // what the editor adds: completion sources, lint, anything CodeMirror takes as an extension
    extensions: {
      type: Array,
      default: () => []
    },
    // the zoomed layout (放大): the editor covers most of the viewport with a larger font; Escape emits zoom-off
    zoomed: {
      type: Boolean,
      default: false
    }
  },
  data () {
    return {
      view: null,
      // a document written by setContent/resetEditor is the page's, not the user's typing: no input event for it
      applying: false
    }
  },
  watch: {
    value (next) {
      // only a value that differs from the document replaces it: the same text would move the cursor
      if (this.view && next !== this.view.state.doc.toString()) {
        this.setContent(next)
      }
    },
    language (next) {
      if (this.view) {
        this.view.dispatch({ effects: this.languageCompartment.reconfigure(languageExtension(next)) })
      }
    },
    extensions (next) {
      if (this.view) {
        this.view.dispatch({ effects: this.extensionCompartment.reconfigure(next) })
      }
    },
    height () {
      if (this.view) {
        this.view.requestMeasure()
      }
    },
    zoomed (next) {
      // a Compartment: the zoom layout and its Escape key go in and out without rebuilding the editor
      if (this.view) {
        this.view.dispatch({ effects: this.zoomCompartment.reconfigure(this.zoomExtensions(next)) })
        this.$nextTick(() => this.view && this.view.requestMeasure())
      }
    }
  },
  mounted () {
    this.languageCompartment = new Compartment()
    this.extensionCompartment = new Compartment()
    this.zoomCompartment = new Compartment()
    const state = EditorState.create({
      doc: this.value,
      extensions: [
        // before basicSetup so its keymaps come second: Tab accepts a completion when one is open
        // and indents otherwise (CodeMirror 5 opened the completion list on Tab and took the keyboard
        // focus with it)
        keymap.of([{
          key: 'Tab',
          run: view => acceptCompletion(view) || indentWithTab(view),
          shift: view => indentWithTab(view)
        }]),
        basicSetup,
        darcula,
        this.languageCompartment.of(languageExtension(this.language)),
        this.extensionCompartment.of(this.extensions),
        this.zoomCompartment.of(this.zoomExtensions(this.zoomed)),
        EditorView.updateListener.of(update => {
          if (update.docChanged && !this.applying) {
            this.$emit('input', update.state.doc.toString())
          }
        })
      ]
    })
    this.view = new EditorView({ state, parent: this.$refs.host })
  },
  beforeDestroy () {
    if (this.view) {
      this.view.destroy()
      this.view = null
    }
  },
  methods: {
    /** What the zoomed state adds: the fixed layout and Escape as the way back (nothing when not zoomed). */
    zoomExtensions (zoomed) {
      return zoomed
        ? [zoomLayout, keymap.of([{ key: 'Escape', run: () => { this.$emit('zoom-off'); return true } }])]
        : []
    },
    /** The EditorView, for what only CodeMirror can do (a measure, a dispatch). */
    getView () {
      return this.view
    },
    /** Replaces the selection with text, like CodeMirror 5's replaceSelection. */
    insert (text) {
      if (!this.view) {
        return
      }
      const range = this.view.state.selection.main
      this.view.dispatch({
        changes: { from: range.from, to: range.to, insert: text },
        selection: { anchor: range.from + text.length },
        scrollIntoView: true
      })
      this.view.focus()
    },
    /** Replaces the whole document without emitting input, like CodeMirror 5's setValue. */
    setContent (text) {
      if (!this.view) {
        return
      }
      this.applying = true
      try {
        this.view.dispatch({ changes: { from: 0, to: this.view.state.doc.length, insert: text || '' } })
      } finally {
        this.applying = false
      }
    }
  }
}
</script>

<style scoped>
.code-editor-6 {
  width: 100%;
  overflow: auto;
  border: 1px solid #3c3f41;
}

/* while zoomed the editor is fixed over the viewport: its place in the page stays as a dashed outline */
.code-editor-6-zoomed {
  border-style: dashed;
  border-color: #555555;
  background: rgba(60, 63, 65, 0.15);
}
</style>
