<template>
  <div class="custom-code-script">
    <div class="quick-script-tag">
      <div class="mybatis-named-tag"
           @click="addSqlTag('foreach')">foreach</div>
      <div class="mybatis-named-tag"
           @click="addSqlTag('if')">if</div>
      <div class="mybatis-named-tag"
           @click="addSqlTag('where')">where</div>
      <div class="mybatis-named-tag"
           @click="addSqlTag('trim')">trim</div>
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
                   :extensions="editorExtensions"></code-editor-6>
  </div>
</template>

<script>
// The Groovy editor of the SCRIPT engine, on CodeMirror 6 (the wrapper); the page's interface to it is
// unchanged: content / editorHeightNum in, resetEditor / setTableHints / queryContent out.
import { keymap } from '@codemirror/view'
import CodeEditor6 from './CodeEditor6.vue'
import { buildGroovyCompletionSource } from '../../utils/scriptCompletion.js'
import { buildScriptLinter, validateNow as forceValidation } from '../../utils/scriptLint.js'

export default {
  name: 'scriptEditor',
  components: {
    CodeEditor6
  },
  data () {
    return {
      value: '',
      // the /completions catalog ({ items, modules, snippets }, or the plain list from an older answer);
      // the source reads it at call time, so setTableHints only replaces the data
      keywordHints: [],
      completionCatalog: null,
      completionSource: buildGroovyCompletionSource(() => this.completionCatalog),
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
    }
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
    addSqlTag: function (tag) {
      let val = ''
      if (tag == 'foreach') {
        val = "\n<foreach open=\"(\" close=\")\" collection=\"\" separator=\",\" item=\"item\" index=\"index\">#{item}</foreach>"
      } else if (tag == 'if') {
        val = "\n<if test=\"\" ></if>"
      } else if (tag == 'choose') {
        val = "\n<choose><when test=\"\"></when></choose>"
      } else if (tag == 'where') {
        val = "\n<where></where>"
      } else if (tag == 'trim') {
        val = "\n<trim prefix=\"\" suffix=\"\" suffixesToOverride=\"\" prefixesToOverride=\"\"></trim>"
      }
      this.$refs.editor.insert(val)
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
    this.editorExtensions = [this.completionSource, this.lintExtension, keymap.of([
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
</style>
