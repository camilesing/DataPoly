<template>
  <div>
    <el-card>
      <!-- The template editor (round 3, D2): the recipe as the interface page would take it. A builtin (or a
           read-only open) is shown as is; a copy starts a user's template with the builtin's content. -->
      <el-form :model="form"
               label-width="120px"
               size="small">
        <el-row>
          <el-col :span="12">
            <el-form-item :label="$t('tpl.name')"
                          required>
              <el-input v-model="form.name"
                        :disabled="readonly || !!form.id && !copying"
                        maxlength="64"></el-input>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item :label="$t('tpl.engine')"
                          required>
              <el-select v-model="form.engine"
                         :disabled="readonly || (!!form.id && !copying)">
                <el-option v-for="e in engines" :key="e" :label="e" :value="e"></el-option>
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row>
          <el-col :span="12">
            <el-form-item :label="$t('tpl.description')">
              <el-input v-model="form.description"
                        :disabled="readonly"
                        maxlength="512"></el-input>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item :label="$t('tpl.enabled')">
              <el-switch v-model="form.enabled"
                         :disabled="readonly || copying"
                         :active-value="true"
                         :inactive-value="false"></el-switch>
              <span v-if="builtin" class="tpl-hint">{{ $t('tpl.builtinReadonly') }}</span>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row>
          <el-col :span="24">
            <el-form-item :label="$t('tpl.script')"
                          required>
              <!-- the SCRIPT engine's editor: lint, completion, snippets; the other engines a plain area -->
              <script-editer v-if="form.engine === 'SCRIPT'"
                             ref="scriptEditer"
                             :input-params="form.params || []"
                             :editorHeightNum="260"
                             :content="form.script || ''"></script-editer>
              <el-input v-else
                        v-model="form.script"
                        type="textarea"
                        :rows="10"
                        :disabled="readonly"></el-input>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row>
          <el-col :span="24">
            <el-form-item :label="$t('tpl.params')">
              <!-- the parameter declaration as the interface page's table spells it (a compact copy) -->
              <el-table :data="form.params"
                        size="mini"
                        border>
                <el-table-column :label="$t('common2.paramName')" min-width="22%">
                  <template slot-scope="scope">
                    <el-input v-model="scope.row.name" size="mini" :disabled="readonly"></el-input>
                  </template>
                </el-table-column>
                <el-table-column :label="$t('common2.paramType')" min-width="16%">
                  <template slot-scope="scope">
                    <el-select v-model="scope.row.type" size="mini" :disabled="readonly">
                      <el-option v-for="t in types" :key="t" :label="t" :value="t"></el-option>
                    </el-select>
                  </template>
                </el-table-column>
                <el-table-column :label="$t('common2.paramLocation')" min-width="16%">
                  <template slot-scope="scope">
                    <el-select v-model="scope.row.location" size="mini" :disabled="readonly">
                      <el-option label="header" value="REQUEST_HEADER"></el-option>
                      <el-option label="body" value="REQUEST_BODY"></el-option>
                      <el-option label="query" value="REQUEST_FORM"></el-option>
                    </el-select>
                  </template>
                </el-table-column>
                <el-table-column :label="$t('common2.required')" min-width="10%">
                  <template slot-scope="scope">
                    <el-checkbox v-model="scope.row.required" :disabled="readonly"></el-checkbox>
                  </template>
                </el-table-column>
                <el-table-column :label="$t('common2.defaultValue')" min-width="18%">
                  <template slot-scope="scope">
                    <el-input v-model="scope.row.defaultValue" size="mini" :disabled="readonly"></el-input>
                  </template>
                </el-table-column>
                <el-table-column v-if="!readonly" :label="$t('common.operation')" width="110">
                  <template slot-scope="scope">
                    <el-button size="mini" icon="el-icon-delete" circle @click="form.params.splice(scope.$index, 1)"></el-button>
                  </template>
                </el-table-column>
              </el-table>
              <el-button v-if="!readonly" size="mini" icon="el-icon-plus" @click="addParam">{{ $t('tpl.addParam') }}</el-button>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row v-if="form.engine !== 'SCRIPT'">
          <el-col :span="24">
            <el-form-item :label="$t('common2.postScript')">
              <el-input v-model="form.postScript"
                        type="textarea"
                        :rows="5"
                        :disabled="readonly"
                        :placeholder="$t('common2.postScriptTip')"></el-input>
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <div style="text-align:center">
        <el-button v-if="!readonly" type="primary" size="small" @click="handleSave">{{ $t('common.save') }}</el-button>
        <el-button size="small" @click="$router.push({ path: '/interface/template' })">{{ $t('common2.back') }}</el-button>
      </div>
    </el-card>
  </div>
</template>

<script>
import scriptEditer from '@/components/codeEditer/scriptEditer'

// Where the interface page stashes a recipe to save as a template (D3); the interface page writes the same key.

export default {
  name: 'ScriptTemplateDetail',
  components: { scriptEditer },
  data () {
    return {
      readonly: false,
      copying: false,
      builtin: false,
      engines: ['SQL', 'SCRIPT', 'GRAPHQL'],
      types: ['STRING', 'LONG', 'DOUBLE', 'BOOLEAN', 'DATE', 'TIME'],
      form: { id: null, name: null, description: null, engine: 'SQL', script: '', params: [], postScript: null, enabled: true }
    }
  },
  mounted () {
    this.form.params = []
    const query = this.$route.query
    if (query.id) {
      this.copying = query.copy === '1'
      this.readonly = query.readonly === '1' && !this.copying
      this.loadDetail(query.id)
    } else if (query.prefill === '1') {
      this.takePrefill()
    }
  },
  methods: {
    loadDetail (id) {
      this.$http({ method: 'GET', url: '/datapoly/manager/api/v1/script-template/detail/' + id }).then(res => {
        if (0 !== res.data.code || !res.data.data) {
          this.$alert(res.data.message, this.$t('tpl.loadFailed'))
          return
        }
        const t = res.data.data
        this.builtin = !!t.builtin
        this.form = {
          id: this.copying ? null : t.id,
          name: this.copying ? t.name + '-' + this.$t('tpl.copySuffix') : t.name,
          description: t.description,
          engine: t.engine,
          script: t.script,
          params: (t.params ? (typeof t.params === 'string' ? JSON.parse(t.params) : t.params) : []).map(p => Object.assign({}, p)),
          postScript: t.postScript,
          enabled: this.copying ? true : !!t.enabled
        }
      })
    },
    /** The recipe the interface page stashed (D3): a new template from an API's engine, body, parameters and post script. */
    takePrefill () {
      let stashed = null
      try {
        stashed = JSON.parse(window.sessionStorage.getItem('dp.template.prefill') || 'null')
      } catch (e) {
        stashed = null
      }
      window.sessionStorage.removeItem('dp.template.prefill')
      if (!stashed) {
        return
      }
      this.form = {
        id: null,
        name: null,
        description: null,
        engine: stashed.engine || 'SQL',
        script: stashed.script || '',
        params: (stashed.params || []).map(p => Object.assign({
          id: this.uuid(), name: p.name, type: p.type, location: p.location, isArray: !!p.isArray, required: !!p.required,
          defaultValue: p.defaultValue || null, remark: p.remark || null
        }, p.validationRegex || p.validationExpr ? { validationRegex: p.validationRegex || null, validationExpr: p.validationExpr || null } : {})),
        postScript: stashed.postScript || null,
        enabled: true
      }
    },
    uuid () {
      return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
        const r = Math.random() * 16 | 0
        return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16)
      })
    },
    addParam () {
      this.form.params.push({ id: this.uuid(), name: '', type: 'STRING', location: 'REQUEST_FORM', isArray: false, required: false, defaultValue: null, remark: null })
    },
    bodyText () {
      if (this.form.engine === 'SCRIPT' && this.$refs.scriptEditer) {
        return this.$refs.scriptEditer.queryContent()[0] || ''
      }
      return this.form.script
    },
    handleSave () {
      const body = this.bodyText()
      if (!this.form.name || !body) {
        this.$alert(this.$t('tpl.nameAndScriptRequired'), this.$t('common.error'))
        return
      }
      const request = {
        id: this.form.id,
        name: this.form.name.trim(),
        description: this.form.description,
        engine: this.form.engine,
        script: body,
        params: this.form.params.filter(p => p.name).map(p => {
          const row = { name: p.name, type: p.type, location: p.location, isArray: !!p.isArray, required: !!p.required, defaultValue: p.defaultValue || null, remark: p.remark || null }
          if (p.validationRegex) row.validationRegex = p.validationRegex
          if (p.validationExpr) row.validationExpr = p.validationExpr
          return row
        }),
        postScript: this.form.engine === 'SCRIPT' ? null : (this.form.postScript || null),
        enabled: this.form.enabled
      }
      const update = !!request.id
      this.$http({
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        url: '/datapoly/manager/api/v1/script-template/' + (update ? 'update' : 'create'),
        data: JSON.stringify(request)
      }).then(res => {
        if (0 === res.data.code) {
          this.$message(this.$t('message.saveSuccess'))
          this.$router.push({ path: '/interface/template' })
        } else if (res.data.message) {
          this.$alert(res.data.message, this.$t('common.error'))
        }
      })
    }
  }
}
</script>

<style scoped>
.tpl-hint {
  margin-left: 12px;
  color: var(--dp-text-secondary);
  font-size: 12px;
}
</style>
