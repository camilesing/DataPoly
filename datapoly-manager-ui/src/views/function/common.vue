<template>
  <div>
    <el-card>
      <el-form :model="form"
               size="mini"
               status-icon
               :rules="rules"
               ref="form"
               label-width="120px">
        <el-row>
          <el-col :span="12">
            <el-form-item :label="$t('fn.name')"
                          prop="name"
                          :required=true>
              <span slot="label">
                {{ $t('fn.name') }}
                <el-tooltip effect="dark"
                            :content="$t('fn.nameTip')"
                            placement="bottom">
                  <i class='el-icon-question' />
                </el-tooltip>
              </span>
              <el-input v-model="form.name"
                        :disabled="readonly || !!form.id"
                        auto-complete="off"></el-input>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item :label="$t('fn.returnType')"
                          prop="returnType">
              <span slot="label">
                {{ $t('fn.returnType') }}
                <el-tooltip effect="dark"
                            :content="$t('fn.returnTypeTip')"
                            placement="bottom">
                  <i class='el-icon-question' />
                </el-tooltip>
              </span>
              <el-input v-model="form.returnType"
                        :disabled="readonly"
                        auto-complete="off"></el-input>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row>
          <el-col :span="24">
            <el-form-item :label="$t('fn.description')"
                          prop="description">
              <el-input v-model="form.description"
                        :disabled="readonly"
                        auto-complete="off"></el-input>
            </el-form-item>
          </el-col>
        </el-row>

        <el-row>
          <el-col :span="24">
            <!-- The declaration the body reads its parameters from: the binding of a call -->
            <div class="fn-section-title">{{ $t('fn.parameters') }}</div>
            <el-table :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                      :data="form.parameters"
                      size="mini"
                      border>
              <el-table-column :label="$t('fn.paramName')"
                               min-width="25%">
                <template slot-scope="scope">
                  <el-input v-model="scope.row.name"
                            :disabled="readonly"
                            size="mini"></el-input>
                </template>
              </el-table-column>
              <el-table-column :label="$t('fn.paramType')"
                               min-width="15%">
                <template slot-scope="scope">
                  <el-select v-model="scope.row.type"
                             :disabled="readonly"
                             size="mini">
                    <el-option v-for="item in paramTypeList"
                               :key="item.value"
                               :label="item.name"
                               :value="item.value"></el-option>
                  </el-select>
                </template>
              </el-table-column>
              <el-table-column :label="$t('fn.paramRequired')"
                               min-width="8%">
                <template slot-scope="scope">
                  <el-switch v-model="scope.row.required"
                             :disabled="readonly"></el-switch>
                </template>
              </el-table-column>
              <el-table-column :label="$t('fn.paramDefault')"
                               min-width="18%">
                <template slot-scope="scope">
                  <el-input v-model="scope.row.defaultValue"
                            :disabled="readonly"
                            size="mini"></el-input>
                </template>
              </el-table-column>
              <el-table-column :label="$t('fn.paramRemark')"
                               min-width="24%">
                <template slot-scope="scope">
                  <el-input v-model="scope.row.remark"
                            :disabled="readonly"
                            size="mini"></el-input>
                </template>
              </el-table-column>
              <el-table-column :label="$t('common.operation')"
                               min-width="10%"
                               v-if="!readonly">
                <template slot-scope="scope">
                  <el-button size="mini"
                             type="text"
                             icon="el-icon-delete"
                             @click="removeParam(scope.$index)"></el-button>
                </template>
              </el-table-column>
            </el-table>
            <div class="fn-param-actions"
                 v-if="!readonly">
              <el-button size="mini"
                         icon="el-icon-plus"
                         @click="addParam">{{ $t('fn.addParam') }}</el-button>
            </div>
          </el-col>
        </el-row>

        <el-row>
          <el-col :span="24">
            <div class="fn-section-title">
              {{ $t('fn.body') }}
              <el-tooltip effect="dark"
                          :content="$t('fn.bodyTip')"
                          placement="bottom">
                <i class='el-icon-question' />
              </el-tooltip>
            </div>
            <script-editer ref="scriptEditer"
                           :input-params="form.parameters"
                           :editorHeightNum="editorHeightNum"
                           :content="form.script"></script-editer>
          </el-col>
        </el-row>

        <el-row>
          <el-col :span="24">
            <div class="fn-section-title">
              {{ $t('fn.debug') }}
              <el-tooltip effect="dark"
                          :content="$t('fn.debugTip')"
                          placement="bottom">
                <i class='el-icon-question' />
              </el-tooltip>
            </div>
            <div class="fn-debug-bar">
              <el-select v-model="debugDataSourceId"
                         :placeholder="$t('fn.dataSource')"
                         size="mini"
                         style="width:320px">
                <el-option v-for="item in connectionList"
                           :key="item.id"
                           :label="'[' + item.id + ']' + item.name"
                           :value="item.id"></el-option>
              </el-select>
              <el-button type="primary"
                         size="mini"
                         icon="el-icon-video-play"
                         @click="handleDebug">{{ $t('fn.debug') }}</el-button>
            </div>
          </el-col>
        </el-row>

        <el-row>
          <el-col :span="24">
            <div class="fn-section-title">{{ $t('fn.usages') }}</div>
            <div class="fn-usages">
              <div v-if="usagesLoading">{{ $t('common.loading') }}</div>
              <div v-else-if="!form.id"
                   class="fn-usages-empty">{{ $t('fn.usagesEmpty') }}</div>
              <div v-else-if="!usages.length"
                   class="fn-usages-empty">{{ $t('fn.usagesEmpty') }}</div>
              <div v-for="usage in usages"
                   :key="usage.apiId + ':' + usage.line"
                   class="fn-usage-row"
                   @click="openApi(usage.apiId)">
                <span class="fn-usage-name">{{ usage.name }}</span>
                <span class="fn-usage-path">{{ usage.path }}</span>
                <span class="fn-usage-line">{{ $t('common2.traceLine', { n: usage.line }) }}</span>
                <code class="fn-usage-snippet">{{ usage.snippet }}</code>
              </div>
            </div>
          </el-col>
        </el-row>
      </el-form>

      <div class="fn-actions"
           v-if="!readonly">
        <el-button size="mini"
                   @click="handleCancel">{{ $t('fn.cancel') }}</el-button>
        <el-button size="mini"
                   @click="handleValidate">{{ $t('fn.validate') }}</el-button>
        <el-button v-if="$can('SCRIPT_FUNCTION','C') && !form.id"
                   type="primary"
                   size="mini"
                   @click="handleSave(false)">{{ $t('fn.create') }}</el-button>
        <el-button v-if="$can('SCRIPT_FUNCTION','U') && form.id"
                   type="primary"
                   size="mini"
                   @click="handleSave(true)">{{ $t('fn.save') }}</el-button>
      </div>
    </el-card>

    <!-- The debug drawer: the body runs as an API script would, with the declared parameters as the inputs -->
    <el-drawer :title="$t('fn.debug')"
               :visible.sync="showDebugDrawer"
               direction="ltr"
               size="65%"
               :with-header="true">
      <el-card>
        <div class="fn-section-title">{{ $t('fn.debugParams') }}</div>
        <el-table :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                  :data="debugParams"
                  size="mini"
                  border>
          <el-table-column :label="$t('fn.paramName')"
                           min-width="30%">
            <template slot-scope="scope">{{ scope.row.name }}</template>
          </el-table-column>
          <el-table-column :label="$t('fn.paramType')"
                           min-width="15%">
            <template slot-scope="scope">{{ scope.row.type }}</template>
          </el-table-column>
          <el-table-column :label="$t('fn.value')"
                           min-width="55%">
            <template slot-scope="scope">
              <el-input v-model="scope.row.value"
                        size="mini"></el-input>
            </template>
          </el-table-column>
        </el-table>
        <div class="fn-debug-bar">
          <el-button type="primary"
                     size="mini"
                     icon="el-icon-video-play"
                     @click="handleExecuteDebug">{{ $t('fn.debug') }}</el-button>
        </div>
        <el-tabs type="border-card">
          <el-tab-pane :label="$t('common2.executeResult')">
            <json-viewer :value="debugResponse"
                         :expand-depth=5
                         copyable
                         boxed
                         sort></json-viewer>
          </el-tab-pane>
          <el-tab-pane :label="$t('common2.executeInfo')">
            <div class="fn-debug-log">{{ debugConsoleLog }}<br /></div>
          </el-tab-pane>
        </el-tabs>
      </el-card>
    </el-drawer>
  </div>
</template>

<script>
// The script function editor (D4): name/description/returns, the parameter declaration, the body in the
// Groovy editor (lint, completion, snippets, zoom — everything the API script editor has), a debug drawer that
// runs the body the way an API script runs (POST /assignment/debug with the declared parameters as the inputs,
// a chosen datasource for db), and the list of APIs calling it. Save is the sandbox's own check; an update
// cannot rename — the field is locked once the function exists.
import scriptEditer from '@/components/codeEditer/scriptEditer'
import JsonViewer from 'vue-json-viewer'

export default {
  name: 'ScriptFunctionCommon',
  components: { scriptEditer, JsonViewer },
  data () {
    return {
      readonly: false,
      form: {
        id: null,
        name: '',
        description: '',
        returnType: '',
        parameters: [],
        script: '',
        enabled: true
      },
      paramTypeList: [],
      connectionList: [],
      editorHeightNum: 320,
      rules: {
        name: [{ required: true, message: this.$t('fn.name'), trigger: 'blur' }]
      },
      usages: [],
      usagesLoading: false,
      debugDataSourceId: null,
      showDebugDrawer: false,
      debugParams: [],
      debugResponse: {},
      debugConsoleLog: ''
    }
  },
  mounted () {
    this.initParamTypeList()
    this.loadConnections()
    const id = this.$route.query.id
    if (id) {
      this.readonly = this.$route.query.readonly === '1'
      this.loadDetail(id)
      this.loadUsages(id)
    }
  },
  methods: {
    initParamTypeList () {
      this.paramTypeList = [
        { name: this.$t('common2.integer'), value: 'LONG' },
        { name: this.$t('common2.float'), value: 'DOUBLE' },
        { name: this.$t('common2.string'), value: 'STRING' },
        { name: this.$t('common2.date'), value: 'DATE' },
        { name: this.$t('common2.time'), value: 'TIME' },
        { name: this.$t('common2.boolean'), value: 'BOOLEAN' },
        { name: this.$t('common2.object'), value: 'OBJECT' }
      ]
    },
    loadConnections () {
      this.$http({
        method: 'GET',
        url: '/datapoly/manager/api/v1/datasource/list/name'
      }).then(res => {
        if (0 === res.data.code) {
          this.connectionList = res.data.data || []
        }
      })
    },
    loadDetail (id) {
      this.$http({
        method: 'GET',
        url: '/datapoly/manager/api/v1/script-function/detail/' + id
      }).then(res => {
        if (0 === res.data.code) {
          const d = res.data.data
          this.form = {
            id: d.id,
            name: d.name,
            description: d.description || '',
            returnType: d.returnType || '',
            parameters: (d.parameters || []).map(p => ({
              name: p.name, type: p.type || 'STRING', required: !!p.required, defaultValue: p.defaultValue || '', remark: p.remark || ''
            })),
            script: d.script || '',
            enabled: !!d.enabled
          }
        } else {
          this.$alert(res.data.message, this.$t('fn.loadFailed'))
        }
      })
    },
    loadUsages (id) {
      this.usagesLoading = true
      this.$http({
        method: 'GET',
        url: '/datapoly/manager/api/v1/script-function/' + id + '/usages'
      }).then(res => {
        this.usagesLoading = false
        this.usages = 0 === res.data.code && Array.isArray(res.data.data) ? res.data.data : []
      }).catch(() => {
        this.usagesLoading = false
        this.usages = []
      })
    },
    openApi (apiId) {
      this.$router.push({ path: '/interface/detail', query: { id: apiId } })
    },
    addParam () {
      this.form.parameters.push({ name: '', type: 'STRING', required: false, defaultValue: '', remark: '' })
    },
    removeParam (index) {
      this.form.parameters.splice(index, 1)
    },
    body () {
      return this.$refs.scriptEditer ? this.$refs.scriptEditer.queryContent()[0] : ''
    },
    handleValidate () {
      if (this.$refs.scriptEditer) {
        this.$refs.scriptEditer.validateNow()
      }
    },
    handleSave (isUpdate) {
      this.$refs.form.validate(valid => {
        if (!valid) {
          return
        }
        const body = this.body()
        if (!body.trim()) {
          this.$alert(this.$t('fn.body'), this.$t('common2.parseError'), { type: 'error' })
          return
        }
        for (const param of this.form.parameters) {
          if (!param.name || !param.name.trim()) {
            this.$alert(this.$t('fn.paramName'), this.$t('common2.parseError'), { type: 'error' })
            return
          }
        }
        this.$http({
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          url: '/datapoly/manager/api/v1/script-function/' + (isUpdate ? 'update' : 'create'),
          data: window.JSON.stringify({
            id: isUpdate ? this.form.id : null,
            name: this.form.name,
            description: this.form.description,
            returnType: this.form.returnType,
            parameters: this.form.parameters,
            script: body,
            enabled: this.form.enabled
          })
        }).then(res => {
          if (0 === res.data.code) {
            this.$message(this.$t('fn.saved'))
            if (!isUpdate && res.data.data) {
              this.form.id = res.data.data
            }
            if (this.form.id) {
              this.loadUsages(this.form.id)
            }
          } else {
            // the backend's refusal carries the diagnostic: show it, the editor marks nothing by itself here
            this.$alert(res.data.message, this.$t('common2.parseError'), { type: 'error' })
          }
        })
      })
    },
    handleCancel () {
      this.$router.push({ path: '/interface/function' })
    },
    handleDebug () {
      const body = this.body()
      if (!body.trim()) {
        this.$alert(this.$t('fn.body'), this.$t('common2.parseError'), { type: 'error' })
        return
      }
      if (!this.debugDataSourceId) {
        this.$alert(this.$t('common2.selectDatasourceTip'), this.$t('common2.parseError'), { type: 'error' })
        return
      }
      // the debug inputs are the declared parameters, their values whatever the last debug left
      const previous = new Map(this.debugParams.map(p => [p.name, p.value]))
      this.debugParams = this.form.parameters.map(p => ({
        name: p.name,
        type: p.type || 'STRING',
        isArray: false,
        required: !!p.required,
        defaultValue: p.defaultValue || '',
        remark: p.remark || '',
        value: previous.has(p.name) ? previous.get(p.name) : null,
        arrayValues: [],
        children: []
      }))
      this.debugResponse = {}
      this.debugConsoleLog = ''
      this.showDebugDrawer = true
    },
    handleExecuteDebug () {
      this.$http({
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        url: '/datapoly/manager/api/v1/assignment/debug',
        data: window.JSON.stringify({
          dataSourceId: this.debugDataSourceId,
          engine: 'SCRIPT',
          namingStrategy: 'CAMEL_CASE',
          formatMap: [],
          contextList: [this.body()],
          dollarAllowed: false,
          paramValues: this.debugParams
        })
      }).then(res => {
        if (0 === res.data.code) {
          this.debugResponse = res.data.data.answer
          this.debugConsoleLog = res.data.data.logs
        } else {
          const failure = res.data.data || {}
          if (failure.logs) {
            this.debugConsoleLog = failure.logs
          }
          this.$alert(res.data.message, this.$t('common2.parseError'), { type: 'error' })
        }
      })
    }
  }
}
</script>

<style scoped>
.fn-section-title {
  margin: 10px 0 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--dp-text-primary);
}

.fn-param-actions,
.fn-debug-bar {
  margin-top: 6px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.fn-usages {
  max-height: 240px;
  overflow: auto;
  font-size: 12px;
}

.fn-usages-empty {
  color: var(--dp-text-secondary);
  padding: 6px 0;
}

.fn-usage-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 3px 6px;
  cursor: pointer;
  border-radius: 3px;
}

.fn-usage-row:hover {
  background: var(--dp-bg-inset);
}

.fn-usage-name { font-weight: 500; }
.fn-usage-path,
.fn-usage-line { color: var(--dp-text-secondary); white-space: nowrap; }
.fn-usage-snippet {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: var(--dp-font-code, monospace);
}

.fn-actions {
  margin-top: 12px;
  text-align: right;
}

.fn-debug-log {
  white-space: pre-line;
  font-family: var(--dp-font-code, monospace);
  font-size: 12px;
}
</style>
