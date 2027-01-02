<template>
  <div class="custom-code-script">
    <div class="quick-script-tag">
      <span class="snippet-group-label">{{ $t('common2.snippetSql') }}</span>
      <div v-for="snippet in sqlSnippets"
           :key="snippet.name"
           class="mybatis-named-tag"
           @click="addSqlTag(snippet.name)">{{ snippet.name }}</div>
      <span class="snippet-group-label">{{ $t('common2.snippetGroovy') }}</span>
      <div v-for="snippet in groovySnippets"
           :key="snippet.name"
           class="mybatis-named-tag"
           @click="insertSnippet(snippet.name)">{{ $t(snippet.label) }}</div>
      <div class="mybatis-named-tag zoom-tag"
           :class="{ 'zoom-tag-on': zoomed }"
           :title="$t('common2.editorZoomTip')"
           @click="zoomed = !zoomed">{{ $t(zoomed ? 'common2.editorZoomRestore' : 'common2.editorZoom') }}</div>
      <div class="mybatis-named-tag validate-tag"
           @click="validateNow()">{{ $t('common2.validateScript') }}</div>
      <span v-if="lintStatusText"
            class="lint-status"
            :class="lintStatus.ok ? 'lint-ok' : 'lint-problems'">{{ lintStatusText }}</span>
    </div>
    <code-editor-6 ref="editor"
                   v-model="value"
                   language="groovy"
                   :height="editorHeightNum"
                   :extensions="editorExtensions"
                   :zoomed="zoomed"
                   @zoom-off="zoomed = false"></code-editor-6>
  </div>
</template>

<script>
// The Groovy editor of the SCRIPT engine, on CodeMirror 6 (the wrapper); the page's interface to it is
// unchanged: content / editorHeightNum in, resetEditor / setTableHints / queryContent out.
import { keymap } from '@codemirror/view'
import CodeEditor6 from './CodeEditor6.vue'
import { GROOVY_SNIPPETS, SQL_SNIPPETS, snippetByName } from '../../utils/editorSnippets.js'
import { hoverTooltip } from '@codemirror/view'
import { buildGroovyCompletionSource, buildGroovyHover } from '../../utils/scriptCompletion.js'
import { buildScriptLinter, validateNow as forceValidation, markRuntimeError } from '../../utils/scriptLint.js'

export default {
  name: 'scriptEditor',
  components: {
    CodeEditor6
  },
  data () {
    return {
      value: '',
      // the tag row's two groups: the MyBatis tags for the db.* SQL strings, the Groovy templates
      sqlSnippets: SQL_SNIPPETS,
      groovySnippets: GROOVY_SNIPPETS,
      // the zoomed layout (放大): the editor covers most of the viewport
      zoomed: false,
      // the /completions catalog ({ items, modules, snippets }, or the plain list from an older answer);
      // the source reads it at call time, so setTableHints only replaces the data
      keywordHints: [],
      completionCatalog: null,
      // the module members, the script's own variables, the keywords, the allowed packages' classes and
      // members (through the manager), and the API's input parameters after #{} (C1)
      completionSource: buildGroovyCompletionSource(() => this.completionCatalog, {
        http: this.$http,
        paramNames: () => (this.inputParams || []).map(param => param.name).filter(Boolean)
      }),
      // the hover (C2): a module call, a table-chain method or a class name shows its signature and doc
      hoverSource: buildGroovyHover(() => this.completionCatalog, { http: this.$http }),
      // the script is compiled under the sandbox (never run) 500 ms after the typing paused; the
      // answer is drawn as diagnostics, and heard here for the status line
      lintStatus: null,
      lintExtension: buildScriptLinter({
        http: this.$http,
        t: key => this.$t(key),
        onResult: result => { this.lintStatus = result }
      }),
      editorExtensions: []
    }
  },
  props: {
    content: {
      type: String,
      default: ''
    },
    editorHeightNum: {
      type: Number,
      default: 300
    },
    // the API's input parameters: their names complete after #{} in a SQL string
    inputParams: {
      type: Array,
      default: () => []
    }
  },
  watch: {
    // the source reads the names at call time through the closure; nothing to rebuild
    inputParams () {}
  },
  computed: {
    lintStatusText: function () {
      if (!this.lintStatus || this.lintStatus.empty) {
        return ''
      }
      return this.lintStatus.count
        ? this.$t('common2.lintProblems', { n: this.lintStatus.count })
        : this.$t('common2.lintOk')
    }
  },
  methods: {
    /** The Validate button: compile now, without waiting for the typing pause. */
    validateNow: function () {
      forceValidation(this.$refs.editor && this.$refs.editor.getView())
    },
    /**
     * A debug run's failure at the script's line (the backend names it): an error diagnostic through the
     * lint facet, drawn like a compile error and replaced by the next lint run. Null when there was no line.
     */
    markRuntimeError: function (errorLine, message) {
      return markRuntimeError(this.$refs.editor && this.$refs.editor.getView(), errorLine, message, this.value)
    },
    /** Marks one line of the script (a debug trace's step): the wrapper draws the band; 0 / null clears it. */
    highlightLine: function (line) {
      if (this.$refs.editor && this.$refs.editor.highlightLine) {
        this.$refs.editor.highlightLine(line)
      }
    },
    highlightedLine: function () {
      return this.$refs.editor && this.$refs.editor.highlightedLine ? this.$refs.editor.highlightedLine() : 0
    },
    /** A MyBatis tag (the SQL group): its text goes in at the cursor — it is for the db.* SQL strings. */
    addSqlTag: function (tag) {
      this.insertInto('sqlSnippets', tag)
    },
    /** A Groovy template (the transaction, an http call, log/json, a paged query). */
    insertSnippet: function (name) {
      this.insertInto('groovySnippets', name)
    },
    insertInto: function (list, name) {
      const snippet = snippetByName(this[list], name)
      if (snippet) {
        this.$refs.editor.insert(snippet.text)
      }
    },
    setTableHints: function (catalog) {
      this.completionCatalog = catalog && !Array.isArray(catalog) ? catalog : { items: catalog || [] }
    },
    queryContent: function () {
      return [this.value]
    },
    resetEditor: function (value) {
      this.value = value
    }
  },
  created () {
    // Cmd/Ctrl-S validates now too; the wrapper puts its own keymaps after these
    this.editorExtensions = [this.completionSource, hoverTooltip(this.hoverSource, { hideOnTraverse: true }), this.lintExtension, keymap.of([
      { key: 'Mod-s', run: view => { forceValidation(view); return true }, preventDefault: true }
    ])]
  },
  mounted () {
    this.value = this.content
  }
}
</script>

<style scoped>
.custom-code-script {
  font-size: 13px;
  line-height: 150%;
}
.quick-script-tag {
  display: flex;
  float: right;
}

.validate-tag {
  background-color: #2d8cf0 !important;
}

.quick-script-tag .snippet-group-label {
  color: var(--dp-text-secondary, #94a3b8);
  font-size: 12px;
  line-height: 22px;
  margin: 2px 6px 0 2px;
}

/* the hover's content: the signature in monospace, the doc below */
::v-deep .cm-groovy-hover {
  max-width: 480px;
  padding: 4px 2px;
  font-size: 12px;
  line-height: 1.6;
  white-space: normal;
}

::v-deep .cm-groovy-hover code {
  font-family: var(--dp-font-code, monospace);
  color: #2d8cf0;
}

.lint-status {
  line-height: 22px;
  margin: 2px 2px 2px 8px;
  font-size: 12px;
}

.lint-ok {
  color: #19be6b;
}

.lint-problems {
  color: #ed4014;
}

.quick-script-tag .mybatis-named-tag {
  background-color: #170f7cb9;
  color: #fff;
  border-radius: 3px;
  margin: 2px;
  line-height: 22px;
  padding: 0 5px;
  cursor: pointer;
}

/* the restore button stays reachable above the zoomed editor, wherever the page is scrolled */
.quick-script-tag .zoom-tag-on {
  position: fixed;
  top: 1vh;
  right: 2vw;
  z-index: 3001;
}
</style>
