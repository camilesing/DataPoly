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
    <editor v-model="value"
            ref="aceEditor"
            @init="editorInit"
            lang="groovy"
            theme="vibrant_ink"
            :height="editorHeightNum"
            :options="options"></editor>
  </div>
</template>

<script>
// https://blog.csdn.net/sunsineq/article/details/116980241

import Editor from 'vue2-ace-editor'
export default {
  name: 'scriptEditor',
  components: {
    Editor
  },
  data () {
    return {
      editor: null,
      value: "",
      keywordHints: [],
      options: {
        enableBasicAutocompletion: true,
        enableSnippets: true,
        enableLiveAutocompletion: true,
        showPrintMargin: false,
        showLineNumbers: true,
        tabSize: 6,
        fontSize: 14,
      },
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
    editorInit: function (editor) {
      this.editor = editor;
      require('brace/ext/language_tools') //language extension prerequsite...
      require('brace/mode/groovy')    //language
      require('brace/theme/chrome')   // theme
      require('brace/theme/vibrant_ink') // theme
      require('brace/snippets/groovy') //snippet
      this.registerCompleter()
    },
    /**
     * One completer per editor instance, registered once when the editor is created. ace keeps
     * every completer for the life of the page (its list has no removal API), so registering
     * again on each setTableHints piled up closures that all kept answering, each with the hint
     * list of its own day. This one reads this.keywordHints at call time; setTableHints only
     * replaces the data.
     */
    registerCompleter: function () {
      let langTools = ace.acequire('ace/ext/language_tools')
      const completer = {
        getCompletions: (editor, session, pos, prefix, callback) => {
          // ace 的补全器列表全局共享、没有移除 API：每次进页面新建的编辑器都会再注册一个，
          // 每个补全器只应答自己那个编辑器的请求，否则重进 N 次后同一份提示会重复 N 份
          if (editor !== this.editor) {
            return callback(null, [])
          }
          if (prefix.length === 0) {
            return callback(null, [])
          }
          return callback(null, this.keywordHints)
        }
      }
      langTools.addCompleter(completer)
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
      this.editor.insert(val)
    },
    setTableHints: function (data) {
      this.keywordHints = []
      for (let i = 0; i < data.length; i++) {
        this.keywordHints.push(data[i]);
      }
    },
    queryContent: function () {
      return [this.editor.getValue()]
    },
    resetEditor: function (value) {
      this.editor.setValue(value);
    }
  },
  mounted () {
    this.value = this.content
  },
  watch: {
    editorHeightNum (newVal, OldVal) {
      this.editorHeightNum = newVal;
    }
  },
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
