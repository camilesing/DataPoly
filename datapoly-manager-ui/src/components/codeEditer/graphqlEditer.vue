<template>
  <div class="custom-code-script">
    <div class="quick-script-tag">
      <div class="mybatis-named-tag"
           @click="addSnippet('query')">type Query</div>
      <div class="mybatis-named-tag"
           @click="addSnippet('sql')">@sql</div>
      <div class="mybatis-named-tag"
           @click="addSqlTag('if')">if</div>
      <div class="mybatis-named-tag"
           @click="addSqlTag('foreach')">foreach</div>
      <div class="mybatis-named-tag zoom-tag"
           :class="{ 'zoom-tag-on': zoomed }"
           :title="$t('common2.editorZoomTip')"
           @click="zoomed = !zoomed">{{ $t(zoomed ? 'common2.editorZoomRestore' : 'common2.editorZoom') }}</div>
    </div>
    <code-editor-6 ref="editor"
                   v-model="value"
                   language="graphql"
                   :height="editorHeightNum"
                   :zoomed="zoomed"
                   @zoom-off="zoomed = false"></code-editor-6>
  </div>
</template>

<script>
// The GraphQL SDL editor, on CodeMirror 6: graphqlSdl.js carries the highlighting (the @sql block
// strings included); the page's interface to the editor is unchanged.
import CodeEditor6 from './CodeEditor6.vue'

export default {
  name: 'graphqlEditer',
  components: {
    CodeEditor6
  },
  data () {
    return {
      value: '',
      // the zoomed layout (放大): the editor covers most of the viewport
      zoomed: false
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
    addSnippet: function (kind) {
      let val = ''
      if (kind == 'query') {
        val = '\ntype Query {\n' +
          '  users(id: Long): [User]\n' +
          '    @sql(sql: """SELECT id, name FROM t_user WHERE 1=1\n' +
          '      <if test="id != null"> AND id = #{id}</if>""")\n' +
          '}\n\n' +
          'type User { id: Long  name: String }\n'
      } else if (kind == 'sql') {
        val = '\n  @sql(sql: """SELECT * FROM T WHERE 1=1\n    <if test=""></if>""")\n'
      }
      this.$refs.editor.insert(val)
    },
    addSqlTag: function (tag) {
      let val = ''
      if (tag == 'foreach') {
        val = "\n<foreach open=\"(\" close=\")\" collection=\"\" separator=\",\" item=\"item\" index=\"index\">#{item}</foreach>"
      } else if (tag == 'if') {
        val = "\n<if test=\"\" ></if>"
      }
      this.$refs.editor.insert(val)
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

/* the restore button stays reachable above the zoomed editor, wherever the page is scrolled */
.quick-script-tag .zoom-tag-on {
  position: fixed;
  top: 1vh;
  right: 2vw;
  z-index: 3001;
}
</style>
