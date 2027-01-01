<template>
  <div>
    <el-button type="primary"
               size='mini'
               v-if="canAddSql"
               @click="addTab()"
               style='left:10px;top:5px;'>{{ $t('common2.addSqlWindow') }}</el-button>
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
    <el-tabs v-model="currentTabName"
             tab-position="top"
             type="border-card"
             closable
             @tab-remove="removeTab"
             @tab-click="handleClickTab()">
      <el-tab-pane v-for="item in editableTabs"
                   :key="item.name"
                   :label="item.title"
                   :name="item.name">
        <code-editor-6 :ref="'editor-' + item.name"
                       :value="item.content"
                       :language="sqlLanguageExtension"
                       :height="editorHeightNum"
                       @input="onContentChange(item.name, $event)"></code-editor-6>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script>
// The SQL editor's windows, on CodeMirror 6: one wrapper per window, the tabs array is the registry —
// queryContent() submits the windows in order, a closed window is gone with its tab. The language is
// @codemirror/lang-sql with the dialect and the table schema of the datasource, reconfigured when the
// hints change; the package's own completion proposes tables and columns.
import CodeEditor6 from './CodeEditor6.vue'
import { sqlLanguage } from './languages/sql.js'
import { toSqlNamespace } from '../../utils/sqlNamespace.js'

export default {
  name: "multiSqlEditer",
  data () {
    return {
      currentTabName: '1',
      editableTabs: [],
      tabIndex: 0,
      sqlLanguageExtension: sqlLanguage()
    }
  },
  props: {
    tabSqls: {
      type: Array,
      default: () => []
    },
    tableHints: {
      type: Object,
      default: () => ({})
    },
    canAddSql: {
      type: Boolean,
      default: true
    },
    editorHeightNum: {
      type: Number,
      default: 300
    }
  },
  components: {
    CodeEditor6
  },
  watch: {
    tabSqls (newVal, OldVal) {
      this.loadTabSqls()
    },
    tableHints: {
      immediate: true,
      handler (hints) {
        this.sqlLanguageExtension = sqlLanguage(null, toSqlNamespace(hints))
      }
    }
  },
  methods: {
    editorOf: function (tabName) {
      const ref = this.$refs['editor-' + tabName]
      return Array.isArray(ref) ? ref[0] : ref
    },
    onContentChange: function (tabName, content) {
      const tab = this.editableTabs.find(item => item.name === tabName)
      if (tab) {
        tab.content = content
      }
    },
    resetEditor: function () {
      this.tabIndex = 0;
      this.editableTabs = [];
    },
    addTab: function (sqlContent) {
      if (this.editableTabs.length >= 6) {
        alert(this.$t('common2.sqlWindowMaxAlert'))
        return
      }
      let newTabName = ++this.tabIndex + '';
      this.editableTabs.push({
        title: this.$t('common2.sqlWindow') + '(' + newTabName + ')',
        name: newTabName,
        content: sqlContent ? sqlContent : ""
      });
      this.currentTabName = newTabName;
    },
    removeTab: function (targetName) {
      let tabs = this.editableTabs;
      let activeName = this.currentTabName;
      if (activeName === targetName) {
        tabs.forEach((tab, index) => {
          if (tab.name === targetName) {
            let nextTab = tabs[index + 1] || tabs[index - 1];
            if (nextTab) {
              activeName = nextTab.name;
            }
          }
        });
      }
      this.editableTabs = tabs.filter(tab => tab.name !== targetName);
      this.currentTabName = activeName;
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

      if (this.editableTabs.length === 0) {
        alert(this.$t('common2.addSqlWindowTip'))
        return
      }
      const editor = this.editorOf(this.currentTabName)
      if (!editor) {
        alert("error happen!");
        return
      }
      editor.insert(val)
    },
    loadTabSqls: function () {
      for (let sql of this.tabSqls) {
        this.addTab(sql)
      }
    },
    setTableHints: function (newVal) {
      this.sqlLanguageExtension = sqlLanguage(null, toSqlNamespace(newVal))
    },
    queryCurrentTabSql: function () {
      const tab = this.editableTabs.find(item => item.name === this.currentTabName)
      return tab ? tab.content : ""
    },
    queryContent: function () {
      return this.editableTabs.map(tab => tab.content)
    },
    handleClickTab (tab, event) {
      // el-tabs toggles panels via display:none; a CodeMirror 6 editor in a hidden panel measured
      // nothing, so it measures again once its panel is shown, then takes the focus
      this.$nextTick(() => {
        const editor = this.editorOf(this.currentTabName)
        if (editor && editor.getView()) {
          editor.getView().requestMeasure()
          editor.getView().focus()
        }
      })
    }
  },
  mounted () {
    this.loadTabSqls()
    this.currentTabName = this.editableTabs.length + ""
  },
  created () {
  },
}
</script>

<style scoped>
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
