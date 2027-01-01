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
    </div>
    <code-editor-6 ref="editor"
                   v-model="value"
                   language="groovy"
                   :height="editorHeightNum"
                   :extensions="[completionSource]"></code-editor-6>
  </div>
</template>

<script>
// The Groovy editor of the SCRIPT engine, on CodeMirror 6 (the wrapper); the page's interface to it is
// unchanged: content / editorHeightNum in, resetEditor / setTableHints / queryContent out.
import CodeEditor6 from './CodeEditor6.vue'
import { buildGroovyCompletionSource } from '../../utils/scriptCompletion.js'

export default {
  name: 'scriptEditor',
  components: {
    CodeEditor6
  },
  data () {
    return {
      value: '',
      // the /completions catalog; the source reads it at call time, so setTableHints only replaces the data
      keywordHints: [],
      completionSource: buildGroovyCompletionSource(() => this.keywordHints)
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
  methods: {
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
    setTableHints: function (data) {
      this.keywordHints = data ? data.slice() : []
    },
    queryContent: function () {
      return [this.value]
    },
    resetEditor: function (value) {
      this.value = value
    }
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
