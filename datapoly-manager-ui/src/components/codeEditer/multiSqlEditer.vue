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
      <el-tab-pane v-for="(item,index) in editableTabs"
                   :key="item.name"
                   :label="item.title"
                   :name="item.name">
        <codemirror class="custom-code-mirror"
                    :ref="editableTabs[index].name"
                    :value="editableTabs[index].content"
                    :options="cmOptions"
                    @ready="onCmReady($event, item.name)"
                    @hook:destroyed="onCmDestroyed(item.name)"
                    @focus="onCmFocus"
                    @inputRead="onCmCodeChange">
        </codemirror>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script>
import { codemirror } from 'vue-codemirror'

import 'codemirror/theme/solarized.css'
import 'codemirror/theme/idea.css'
import 'codemirror/theme/darcula.css'
import 'codemirror/theme/base16-light.css'
import "codemirror/addon/hint/show-hint.css";
import 'codemirror/mode/sql/sql.js'
import 'codemirror/addon/selection/active-line'
import 'codemirror/addon/edit/matchbrackets'

require("codemirror/lib/codemirror");
require("codemirror/mode/sql/sql");
require("codemirror/addon/hint/show-hint");
require("codemirror/addon/hint/sql-hint");

export default {
  name: "multiSqlEditer",
  data () {
    return {
      currentTabName: '1',
      editableTabs: [],
      tabIndex: 0,
      cmMapper: new Map(),
      cmOptions: {
        styleActiveLine: true,
        lineNumbers: true,
        mode: 'text/x-mysql',
        theme: 'darcula',
        lineWrapping: true, // wrap long lines
        fontSize: 10,
        autofocus: true,
        matchBrackets: true,
        extraKeys: { "Tab": "autocomplete" },  // Tab triggers autocomplete
        hintOptions: { // autocomplete options
          completeSingle: false, // do not auto-complete on single match
          tables: {}
        }
      },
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
    codemirror
  },
  watch: {
    tabSqls (newVal, OldVal) {
      this.loadTabSqls()
    },
    tableHints (newVal, OldVal) {
      this.cmOptions.hintOptions.tables = newVal
    },
    editorHeightNum (newVal, OldVal) {
      // Every window, not just the active one: the height is a setting of the editor as a
      // whole, and the other windows used to fall back to the height they were created with
      this.cmMapper.forEach(cm => {
        cm.setSize('100%', newVal + 'px')
      })
    }
  },
  methods: {
    onCmReady (cm, tabName) {
      // Panes rendered in one go (loadTabSqls) all become ready while currentTabName
      // already names the last one, so each editor registers under its own pane name:
      // queryContent() submits whatever this registry holds
      this.cmMapper.set(tabName, cm)
      // the height chosen on the page, also for a window opened after the choice was made
      cm.setSize('100%', this.editorHeightNum + 'px')
    },
    onCmDestroyed (tabName) {
      // A pane closed by the user or dropped when another version is loaded must not
      // leave its editor behind here, or its SQL goes on being submitted
      this.cmMapper.delete(tabName)
    },
    onCmFocus (cm) {
    },
    onCmCodeChange (cm, changeObj) {
      if (/^[a-zA-Z.]/.test(changeObj.text[0])) {
        // Only show hints for letters/dots, not spaces
        cm.showHint()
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
      this.cmMapper.delete(targetName)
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

      if (this.cmMapper.size === 0) {
        alert(this.$t('common2.addSqlWindowTip'))
        return
      }

      var editerInstance = this.cmMapper.get(this.currentTabName);
      if (!editerInstance) {
        alert("error happen!");
        return;
      }
      editerInstance.replaceSelection(val)
    },
    loadTabSqls: function () {
      for (let sql of this.tabSqls) {
        this.addTab(sql)
      }
    },
    setTableHints: function (newVal) {
      this.cmOptions.hintOptions.tables = newVal
    },
    queryCurrentTabSql: function () {
      var cm = this.cmMapper.get(this.currentTabName);
      if (cm) {
        return cm.getValue()
      }
      return ""
    },
    queryContent: function () {
      var sqls = []
      this.cmMapper.forEach((cm, key) => {
        sqls.push(cm.getValue())
      })
      return sqls
    },
    handleClickTab (tab, event) {
      // el-tabs toggles panels via display:none; CodeMirror must recalculate
      // its layout after becoming visible to render and gain focus correctly.
      // $nextTick only guarantees DOM update, not a completed reflow,
      // so setTimeout defers to the next macrotask (after browser paint)
      setTimeout(() => {
        // Prefer instance from cmMapper
        var cm = this.cmMapper.get(this.currentTabName)
        // Fallback: get from $refs if missing in mapper
        if (!cm && this.$refs[this.currentTabName]) {
          var ref = this.$refs[this.currentTabName]
          cm = Array.isArray(ref) ? ref[0].codemirror : ref.codemirror
        }
        if (cm) {
          cm.refresh()
          cm.focus()
        }
      }, 50)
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

.custom-code-mirror {
  font-size: 13px;
  line-height: 150%;
}
</style>
