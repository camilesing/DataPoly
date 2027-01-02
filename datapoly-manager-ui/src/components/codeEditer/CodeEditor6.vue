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
import { EditorView, keymap, Decoration } from '@codemirror/view'
import { Compartment, EditorState, StateEffect, StateField } from '@codemirror/state'
import { basicSetup } from 'codemirror'
import { acceptCompletion } from '@codemirror/autocomplete'
import { indentWithTab } from '@codemirror/commands'
import { languageExtension } from './languages/index.js'
import { darcula, zoomLayout } from './languages/theme.js'

// The one line the page marks (a debug trace's step): a line decoration with a class the theme colours;
// the effect sets it (null clears it), the field keeps it. Read by a test through the DOM.
const setDebugLine = StateEffect.define()
const debugLineField = StateField.define({
  create () {
    return Decoration.none
  },
  update (decorations, tr) {
    decorations = decorations.map(tr.changes)
    for (const effect of tr.effects) {
      if (effect.is(setDebugLine)) {
        decorations = effect.value === null
          ? Decoration.none
          : Decoration.set([Decoration.line({ attributes: { class: 'cm-debug-line' } }).range(effect.value)])
      }
    }
    return decorations
  },
  provide: field => EditorView.decorations.from(field)
})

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
        debugLineField,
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
    /**
     * Marks one line of the document (1-based, the numbering the script author reads) — a debug trace's
     * step, or the line a run failed on — and scrolls it into view; null clears the mark. A line past the
     * end marks the last one, 0 and negatives clear it.
     */
    highlightLine (line) {
      if (!this.view) {
        return
      }
      const doc = this.view.state.doc
      const number = Number(line)
      const at = number > 0 ? Math.min(number, doc.lines) : null
      if (null === at) {
        this.view.dispatch({ effects: setDebugLine.of(null) })
        return
      }
      const pos = doc.line(at).from
      this.view.dispatch({ effects: [setDebugLine.of(pos), EditorView.scrollIntoView(pos, { y: 'center' })] })
    },

    /** The 1-based number of the marked line, 0 when none. */
    highlightedLine () {
      if (!this.view) {
        return 0
      }
      const marked = this.view.state.field(debugLineField)
      let found = 0
      const iter = marked.iter()
      while (iter.value) {
        found = this.view.state.doc.lineAt(iter.from).number
        iter.next()
      }
      return found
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
/* the line a debug trace's step (or a run-time failure) is on: a tinted band, the same in and out of zoom */
::v-deep .cm-debug-line {
  background: rgba(45, 140, 240, 0.18);
  box-shadow: inset 3px 0 0 #2d8cf0;
}

.code-editor-6-zoomed {
  border-style: dashed;
  border-color: #555555;
  background: rgba(60, 63, 65, 0.15);
}
</style>
