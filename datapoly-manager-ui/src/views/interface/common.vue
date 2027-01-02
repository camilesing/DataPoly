<template>
  <el-card>
    <el-row>
      <el-col :span="2">
        <el-button type="primary"
                   size="mini"
                   @click="handleShowTree">
          {{ $t('common2.metadataView') }}
          <i class="el-icon-d-arrow-left"
             v-if="showTree"></i>
          <i class="el-icon-d-arrow-right"
             v-else></i>
        </el-button>
      </el-col>
      <el-col :span="22">
        <div style="float:right">
          <el-tag type="warning"
                  size="mini"
                  v-if="showVersionDetail && viewedVersion"
                  style="margin-right:5px">{{ $t('common2.viewingVersion') }}V{{ viewedVersion }}</el-tag>
          <el-button type="danger"
                     v-if="showVersionDetail"
                     size="mini"
                     @click="handleExitShowVersionDetail">
            <i class="el-icon-question">
              {{ $t('common2.exitVersionView') }}</i>
          </el-button>

          <el-button type="warning"
                     size="mini"
                     @click="handleHelp">
            <i class="el-icon-question">
              {{ $t('common2.help') }}</i>
          </el-button>
          <el-button type="primary"
                     size="mini"
                     @click="handleGoBack">
            <i class="el-icon-d-arrow-left">
              {{ $t('common2.back') }}</i>
          </el-button>

          <el-button type="primary"
                     size="mini"
                     v-if="!isOnlyShowDetail && $can('API','X')"
                     icon="el-icon-arrow-left"
                     @click="handleDebug">
            {{ $t('common2.debug') }}
          </el-button>
          <el-button type="primary"
                     size="mini"
                     v-if="!isOnlyShowDetail && !showVersionDetail && $can('API', isUpdatePage() ? 'U' : 'C')"
                     icon="el-icon-arrow-left"
                     @click="handleSave">
            {{ $t('common2.save') }}
          </el-button>
          <el-button type="success"
                     size="mini"
                     v-if="!isOnlyShowDetail && isUpdatePage() && !showVersionDetail && $can('API','U')"
                     icon="el-icon-s-promotion"
                     :loading="submitting"
                     @click="handleQuickOnline">
            {{ $t('common2.quickOnline') }}
          </el-button>
          <el-button type="primary"
                     size="mini"
                     v-if="isOnlyShowDetail"
                     icon="el-icon-top"
                     @click="handleShowVersionList">
            {{ $t('common2.version') }}
          </el-button>
        </div>
      </el-col>
    </el-row>
    <el-row :gutter=2>
      <el-col :span="4"
              v-if="showTree">
        <div class="grid-content bg-purple">
          <el-select :placeholder="$t('common2.selectDatasource')"
                     v-model="createParam.dataSourceId"
                     @change="loadTreeData">
            <el-option v-for="(item,index) in connectionList"
                       :key="index"
                       :label="`[${item.id}]${item.name}`"
                       :value="item.id"></el-option>
          </el-select>
          <el-tree ref="tree"
                   :empty-text="$t('common2.emptySelectDatasource')"
                   style="min-height: 500px; max-height: 800px; overflow: auto;"
                   :indent=6
                   :data="treeData"
                   :props="props"
                   :load="loadNode"
                   :expand-on-click-node="true"
                   :highlight-current="true"
                   :render-content="renderContent"
                   lazy>
          </el-tree>
        </div>
      </el-col>
      <el-col :span='showTree?20:24'>
        <div class="grid-content bg-purple">
          <el-form size="mini"
                   :model="createParam"
                   :rules="rules"
                   label-position='left'
                   ref="form">
            <el-tabs type="border-card"
                     v-model="tabActiveName">
              <el-tab-pane :label="$t('common2.sqlConfig')"
                           name="basic">
                <el-row>
                  <el-col :span="6">
                    <el-form-item :label="$t('common2.execute')"
                                  label-width="65px">
                      <el-radio-group size="small"
                                      @change="agreeEngineChange"
                                      v-model="createParam.engine">
                        <el-radio-button label="SQL"
                                         :disabled="isUpdatePage() && createParam.engine!=='SQL'">{{ $t('common2.sqlStatement') }}</el-radio-button>
                        <el-radio-button label="SCRIPT"
                                         :disabled="isUpdatePage() && createParam.engine!=='SCRIPT'">{{ $t('common2.groovyScript') }}</el-radio-button>
                        <el-radio-button label="GRAPHQL"
                                         :disabled="isUpdatePage() && createParam.engine!=='GRAPHQL'">{{ $t('common2.graphqlSdl') }}</el-radio-button>
                      </el-radio-group>
                    </el-form-item>
                  </el-col>
                  <el-col :span="6">
                    <el-input-number v-model="editorHeightNum"
                                     size="small"
                                     :step="20"
                                     step-strictly></el-input-number>
                  </el-col>
                </el-row>
                <el-row v-if="createParam.engine==='SQL'">
                  <el-col :span="24">
                    <el-form-item label-width="65px">
                      <span slot="label"
                            style="display:inline-block;">
                        {{ $t('common2.statement') }}
                        <el-tooltip effect="dark"
                                    :content="$t('common2.parseInputParamsTip')"
                                    placement="bottom">
                          <i class='el-icon-question' />
                        </el-tooltip>
                      </span>
                      <multi-sql-editer ref="sqlEditors"
                                        :editorHeightNum="editorHeightNum"
                                        :tableHints="tableHints"
                                        :tabSqls="createParam.sqls"
                                        :canAddSql="!isOnlyShowDetail"></multi-sql-editer>
                    </el-form-item>
                  </el-col>
                </el-row>
                <!-- The templates' group of the editor (round 3, D3): fill the body from a SCRIPT template, or save
                     the page's recipe as one -->
                <el-row v-if="createParam.engine==='SCRIPT' && scriptTemplates.length">
                  <el-col :span="24">
                    <el-form-item label-width="65px">
                      <span slot="label"
                            style="display:inline-block;">&nbsp;</span>
                      <el-select v-model="scriptTemplateChoice"
                                 size="mini"
                                 clearable
                                 :placeholder="$t('tpl.fillScriptPlaceholder')"
                                 style="width:300px"
                                 @change="fillScriptFromTemplate">
                        <el-option v-for="t in scriptTemplates"
                                   :key="t.id"
                                   :label="t.name"
                                   :value="t.id"></el-option>
                      </el-select>
                      <el-button v-if="$can('SCRIPT_FUNCTION','C')"
                                 size="mini"
                                 icon="el-icon-document-add"
                                 style="margin-left:12px"
                                 @click="saveAsTemplate">{{ $t('tpl.saveAsTemplate') }}</el-button>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row v-if="createParam.engine==='SCRIPT'">
                  <el-col :span="24">
                    <el-form-item label-width="65px">
                      <span slot="label"
                            style="display:inline-block;">
                        {{ $t('common2.script') }}
                        <el-tooltip effect="dark"
                                    :content="$t('common2.parseScriptTip')"
                                    placement="bottom">
                          <i class='el-icon-question' />
                        </el-tooltip>
                      </span>
                      <script-editer ref="scriptEditer"
                               :input-params="inputParams"
                                     :editorHeightNum="editorHeightNum"
                                     :content="createParam.script"></script-editer>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row v-if="createParam.engine==='GRAPHQL'">
                  <el-col :span="24">
                    <el-form-item label-width="65px">
                      <span slot="label"
                            style="display:inline-block;">
                        {{ $t('common2.graphqlSdl') }}
                        <el-tooltip effect="dark"
                                    :content="$t('common2.parseGraphqlTip')"
                                    placement="bottom">
                          <i class='el-icon-question' />
                        </el-tooltip>
                      </span>
                      <graphql-editer ref="graphqlEditer"
                                      :editorHeightNum="editorHeightNum"
                                      :content="createParam.script"></graphql-editer>
                    </el-form-item>
                  </el-col>
                </el-row>

                <el-tabs type="border-card"
                         tab-position="left">
                  <el-tab-pane :label="$t('common2.inputParams')">
                    <el-row>
                      <el-col :span="3"
                              v-if="createParam.engine==='SQL'">
                        <el-button type="primary"
                                   size="mini"
                                   icon="el-icon-arrow-down"
                                   v-if="!isOnlyShowDetail && $can('API','X')"
                                   @click="handleParseInputParams">
                          {{ $t('common2.parseInputParams') }}
                        </el-button>
                      </el-col>
                      <el-col :span="3">
                        <el-button type="primary"
                                   size="mini"
                                   icon="el-icon-arrow-down"
                                   v-if="!isOnlyShowDetail && createParam.engine!=='GRAPHQL'"
                                   @click="handleAddInputParams">
                          {{ $t('common2.addInputParams') }}
                        </el-button>
                      </el-col>
                      <el-col :span="3">
                        <el-button type="primary"
                                   size="mini"
                                   icon="el-icon-arrow-down"
                                   v-if="!isOnlyShowDetail && createParam.engine!=='GRAPHQL'"
                                   @click="handleAddPagableParams">
                          {{ $t('common2.pageParams') }}
                        </el-button>
                      </el-col>
                      <el-col :span="15">
                      </el-col>
                    </el-row>
                    <el-table :data="inputParams"
                              :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                              size="mini"
                              default-expand-all
                              row-key="id"
                              :tree-props="{ children: 'children', hasChildren: 'hasChildren' }"
                              border>
                      <template slot="empty">
                        <span>{{ $t('common2.afterSqlParse') }}</span>
                      </template>
                      <el-table-column :label="$t('common2.paramName')"
                                       min-width="35%">
                        <template slot-scope="scope">
                          <el-input v-model="scope.row.name"
                                    type="string"
                                    :disabled="isOnlyShowDetail"> </el-input>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.paramLocation')"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-select v-model="scope.row.location"
                                     :disabled="isOnlyShowDetail">
                            <el-option label='header'
                                       value='REQUEST_HEADER'></el-option>
                            <el-option label='body'
                                       value='REQUEST_BODY'></el-option>
                            <el-option label='query'
                                       value='REQUEST_FORM'></el-option>
                          </el-select>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.paramType')"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-select v-model="scope.row.type"
                                     :disabled="isOnlyShowDetail">
                            <el-option v-for="(item,index) in paramTypeList"
                                       :key="index"
                                       :label="item.name"
                                       :value="item.value"
                                       v-if="shouldInputShowOption(item,scope.row)"></el-option>
                          </el-select>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.isArray')"
                                       min-width="10%">
                        <template slot-scope="scope">
                          <el-checkbox v-model="scope.row.isArray"
                                       :disabled="isOnlyShowDetail"></el-checkbox>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.required')"
                                       min-width="10%">
                        <template slot-scope="scope">
                          <el-checkbox v-model="scope.row.required"
                                       :disabled="isOnlyShowDetail"></el-checkbox>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.defaultValue')"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-input v-model="scope.row.defaultValue"
                                    type="string"
                                    :disabled="isOnlyShowDetail "></el-input>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.description')"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-input v-model="scope.row.remark"
                                    type="string"
                                    :disabled="isOnlyShowDetail"></el-input>
                        </template>
                      </el-table-column>
                      <!-- The declared validations (round 3, B): a regex the value (every element of an array) must
                           fully match, and a SpEL expression over #value that must answer true — scalars only -->
                      <el-table-column :label="$t('common2.validationRegex')"
                                       min-width="20%">
                        <template slot-scope="scope">
                          <el-input v-model="scope.row.validationRegex"
                                    type="string"
                                    :placeholder="$t('common2.validationRegexPlaceholder')"
                                    :disabled="isOnlyShowDetail"></el-input>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.validationExpr')"
                                       min-width="20%">
                        <template slot-scope="scope">
                          <el-input v-model="scope.row.validationExpr"
                                    type="string"
                                    :placeholder="$t('common2.validationExprPlaceholder')"
                                    :disabled="isOnlyShowDetail || scope.row.isArray"
                                    :title="scope.row.isArray ? $t('common2.validationExprArrays') : ''"></el-input>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.operation')"
                                       v-if="!isOnlyShowDetail"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-link icon="el-icon-plus"
                                   v-if="scope.row.type=='OBJECT' && scope.row.location=='REQUEST_BODY'"
                                   @click="addInputSubParamsItem(scope.row)"></el-link>
                          &nbsp;&nbsp;&nbsp;&nbsp;
                          <el-link icon="el-icon-delete"
                                   @click="deleteInputParamsItem(scope.$index,scope.row)"></el-link>
                        </template>
                      </el-table-column>
                    </el-table>
                  </el-tab-pane>
                  <el-tab-pane :label="$t('common2.outputParams')">
                    <el-button type="primary"
                               size="mini"
                               icon="el-icon-arrow-down"
                               v-if="!isOnlyShowDetail"
                               @click="handleAddOutputParams">
                      {{ $t('common2.addOutputParams') }}
                    </el-button>
                    <el-table :data="outputParams"
                              :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                              size="mini"
                              default-expand-all
                              row-key="id"
                              :tree-props="{ children: 'children', hasChildren: 'hasChildren' }"
                              border>
                      <template slot="empty">
                        <span>{{ $t('common2.afterDebugSuccess') }}</span>
                      </template>
                      <el-table-column :label="$t('common2.paramName')"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-input v-model="scope.row.name"
                                    type="string"
                                    :disabled="isOnlyShowDetail"> </el-input>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.paramType')"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-select v-model="scope.row.type"
                                     :disabled="isOnlyShowDetail">
                            <el-option v-for="(item,index) in paramTypeList"
                                       :key="index"
                                       :label="item.name"
                                       :value="item.value"
                                       v-if="shouldOutputShowOption(item,scope.row)"></el-option>
                          </el-select>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.description')"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-input v-model="scope.row.remark"
                                    type="string"
                                    :disabled="isOnlyShowDetail"></el-input>
                        </template>
                      </el-table-column>
                      <el-table-column :label="$t('common2.operation')"
                                       v-if="!isOnlyShowDetail"
                                       min-width="25%">
                        <template slot-scope="scope">
                          <el-link icon="el-icon-plus"
                                   v-if="scope.row.type=='OBJECT'"
                                   @click="addOutputSubParamsItem(scope.row)"></el-link>
                          &nbsp;&nbsp;&nbsp;&nbsp;
                          <el-link icon="el-icon-delete"
                                   @click="deleteOutputParamsItem(scope.$index,scope.row)"></el-link>
                        </template>
                      </el-table-column>
                    </el-table>
                  </el-tab-pane>
                </el-tabs>
              </el-tab-pane>
              <el-tab-pane :label="$t('common2.interfaceConfig')"
                           name="detail">
                <!-- Start from a template (round 3, D3): fills the engine, the body, the parameters and the post
                     script of a new API; nothing is saved until the page is -->
                <el-row v-if="!isUpdatePage() && templateChoices.length">
                  <el-col :span="24">
                    <el-form-item label-width="120px">
                      <span slot="label"
                            style="display:inline-block;">
                        {{ $t('tpl.startFrom') }}
                      </span>
                      <el-select v-model="templateChoice"
                                 size="small"
                                 clearable
                                 :placeholder="$t('tpl.startFromPlaceholder')"
                                 style="width:420px"
                                 @change="applyTemplate">
                        <el-option v-for="t in templateChoices"
                                   :key="t.id"
                                   :label="'[' + t.engine + '] ' + t.name"
                                   :value="t.id"></el-option>
                      </el-select>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row>
                  <!-- The path is the longest value on this tab and the first thing a narrow
                       screen loses: a single-line input (with the prefix taking a fixed slice)
                       clips its tail. It gets the whole row, and once it can no longer be
                       edited it is rendered as a wrapping read-only field instead of an input,
                       so the full URL is always readable. -->
                  <el-col :span="24">
                    <el-form-item :label="$t('common2.path')"
                                  label-width="65px"
                                  :required=true
                                  prop="path">
                      <div v-if="!isPathEditable"
                           class="interface-path-readonly">
                        <span class="interface-path-readonly__prefix">{{ gatewayApiPrefix }}</span>
                        <span class="interface-path-readonly__value">{{ createParam.path || '' }}</span>
                      </div>
                      <el-input v-else
                                v-model="createParam.path">
                        <template v-if="gatewayApiPrefix"
                                  slot="prepend">{{ gatewayApiPrefix }}</template>
                      </el-input>
                      <!-- The prefix comes from /node/prefix and is shown only when that delivered
                           one: the address used to fall back to a host that does not exist -->
                      <div v-if="gatewayPrefixLoaded && !gatewayApiPrefix"
                           class="interface-path-hint">{{ $t('common2.gatewayUnconfigured') }}</div>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row>
                  <el-col :span="12">
                    <el-form-item :label="$t('common2.method')"
                                  label-width="65px"
                                  style="width:80%"
                                  :required=true
                                  prop="method">
                      <el-select v-model="createParam.method"
                                 :disabled="isOnlyShowDetail || $route.query.id>0 || createParam.engine==='GRAPHQL'">
                        <el-option label="GET"
                                   value="GET"
                                   :disabled="createParam.engine==='GRAPHQL'"></el-option>
                        <el-option label="PUT"
                                   value="PUT"
                                   :disabled="createParam.engine==='GRAPHQL'"></el-option>
                        <el-option label="POST"
                                   value="POST"></el-option>
                        <el-option label="DELETE"
                                   value="DELETE"
                                   :disabled="createParam.engine==='GRAPHQL'"></el-option>
                      </el-select>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item :label="$t('common2.type')"
                                  style="width:80%"
                                  label-width="65px"
                                  :required=true
                                  prop="contentType">
                      <el-select v-model="createParam.contentType"
                                 :disabled="isOnlyShowDetail">
                        <el-option v-for="(item,index) in contentTypes"
                                   :key="index"
                                   :label="item"
                                   :value="item"></el-option>
                      </el-select>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row>
                  <el-col :span="12">
                    <el-form-item :label="$t('mcp.name')"
                                  label-width="65px"
                                  style="width:80%"
                                  :required=true
                                  prop="name">
                      <el-input v-model="createParam.name"
                                auto-complete="off"
                                :disabled="isOnlyShowDetail"></el-input>
                    </el-form-item>
                  </el-col>
                  <el-col :span="12">
                    <el-form-item :label="$t('common2.module')"
                                  label-width="65px"
                                  :required=true
                                  style="width:80%"
                                  prop="module">
                      <el-select v-model="createParam.module"
                                 :placeholder="$t('common2.pleaseSelect')"
                                 :disabled="isOnlyShowDetail">
                        <el-option v-for="(item,index) in moduleList"
                                   :key="index"
                                   :label="`[${item.id}]${item.name}`"
                                   :value="item.id"></el-option>
                      </el-select>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row>
                  <el-col :span="12">
                    <el-form-item :label="$t('common2.auth')"
                                  label-width="65px"
                                  style="width:80%"
                                  :required=true
                                  prop="group">
                      <el-select v-model="createParam.group"
                                 :placeholder="$t('common2.pleaseSelect')"
                                 :disabled="isOnlyShowDetail">
                        <el-option v-for="(item,index) in groupList"
                                   :key="index"
                                   :label="`[${item.id}]${item.name}`"
                                   :value="item.id"></el-option>
                      </el-select>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row v-if="createParam.engine==='SCRIPT'">
                  <el-col :span="24">
                    <el-form-item :label="$t('common2.scriptTimeoutSeconds')"
                                  label-width="120px">
                      <el-input-number v-model="createParam.scriptTimeoutSeconds"
                                       :min="1"
                                       :max="86400"
                                       :placeholder="$t('common2.scriptTimeoutPlaceholder')"
                                       :disabled="isOnlyShowDetail">
                      </el-input-number>
                    </el-form-item>
                  </el-col>
                </el-row>
                <!-- The post script (F4): on the SQL and GraphQL engines, a Groovy body that runs after the engine
                     answered — result is the answer, a non-null return replaces it. The SCRIPT engine's editor
                     again, as its own instance: the lint, completion and snippets are the same. -->
                <el-row v-if="createParam.engine==='SQL' || createParam.engine==='GRAPHQL'">
                  <el-col :span="24">
                    <el-form-item label-width="120px">
                      <span slot="label"
                            style="display:inline-block;">
                        {{ $t('common2.postScript') }}
                        <el-tooltip effect="dark"
                                    :content="$t('common2.postScriptTip')"
                                    placement="top">
                          <i class='el-icon-question' />
                        </el-tooltip>
                      </span>
                      <script-editer ref="postScriptEditer"
                                     :input-params="inputParams"
                                     :editorHeightNum="postScriptEditorHeight"
                                     :content="createParam.postScript || ''"></script-editer>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row>
                  <el-col :span="24">
                    <el-form-item :label="$t('common2.allowDollarSubstitution')"
                                  label-width="120px">
                      <el-switch v-model="createParam.dollarAllowed"
                                 active-color="#13ce66"
                                 :active-value="true"
                                 :inactive-value="false"
                                 :active-text="$t('setting.open')"
                                 :inactive-text="$t('setting.closeText')"
                                 :disabled="isOnlyShowDetail">
                      </el-switch>
                    </el-form-item>
                  </el-col>
                </el-row>
                <el-row>
                  <el-col :span="24">
                    <el-form-item :label="$t('common2.description')"
                                  label-width="60px"
                                  prop="description"
                                  style="width:100%">
                      <el-input type="textarea"
                                v-model="createParam.description"
                                :disabled="isOnlyShowDetail"
                                auto-complete="off"></el-input>
                    </el-form-item>
                  </el-col>
                </el-row>
              </el-tab-pane>
              <el-tab-pane :label="$t('common2.outputFormat')"
                           name="outputParams">
                <el-row>
                  <el-col :span="12">
                    <div>
                      <el-form-item label-width="120px"
                                    prop="namingStrategy"
                                    style="width:60%">
                        <span slot="label"
                              style="display:inline-block;">
                          {{ $t('common2.namingStrategy') }}
                          <el-tooltip effect="dark"
                                      :content="$t('common2.namingStrategyTip')"
                                      placement="top">
                            <i class='el-icon-question' />
                          </el-tooltip>
                        </span>
                        <el-select v-model="createParam.namingStrategy"
                                   :placeholder="$t('common2.pleaseSelect')"
                                   :disabled="isOnlyShowDetail">
                          <el-option v-for="(item,index) in responseNamingStrategy"
                                     :key="index"
                                     :label="`[${item.key}]${item.value}`"
                                     :value="`${item.key}`"></el-option>
                        </el-select>
                      </el-form-item>
                    </div>
                  </el-col>
                </el-row>
                <el-row>
                  <el-col :span="12">
                    <el-form-item :label="$t('common2.dataFormat')"
                                  label-width="120px"
                                  prop="formatMap"
                                  style="width:60%">
                      <div v-for="item in createParam.formatMap"
                           :key="item.key"
                           v-bind="item">
                        {{item.remark}}:
                        <el-input type="text"
                                  :key="item.key"
                                  v-model="item.value"
                                  :disabled="isOnlyShowDetail"
                                  :value="item.value"> </el-input>
                      </div>
                    </el-form-item>
                  </el-col>
                </el-row>
              </el-tab-pane>
              <el-tab-pane :label="$t('common2.cacheConfig')"
                           name="cacheConfig">
                <el-form-item :label="$t('common2.cacheMethod')"
                              label-width="120px"
                              style="width:60%">
                  <el-select v-model="createParam.cacheKeyType"
                             style="width:40%"
                             :disabled="isOnlyShowDetail">
                    <el-option v-for="item in cacheKeyTypeList"
                               :key="item.value"
                               :label="item.name"
                               :value="item.value"></el-option>
                  </el-select>
                </el-form-item>
                <el-form-item label-width="120px"
                              style="width:60%"
                              v-show="createParam.cacheKeyType==='SPEL'">
                  <span slot="label"
                        style="display:inline-block;">
                    {{ $t('common2.spelExpression') }}
                    <el-tooltip effect="dark"
                                :content="$t('common2.spelTip')"
                                placement="top">
                      <i class='el-icon-question' />
                    </el-tooltip>
                  </span>
                  <el-input v-model="createParam.cacheKeyExpr"
                            auto-complete="off"
                            style="width:75%"
                            :disabled="isOnlyShowDetail"></el-input>
                </el-form-item>
                <el-form-item :label="$t('common2.expireSeconds')"
                              label-width="120px"
                              style="width:60%"
                              v-show="createParam.cacheKeyType==='SPEL'|| createParam.cacheKeyType==='AUTO'">
                  <el-input-number v-model="createParam.cacheExpireSeconds"
                                   size="small"
                                   :min="10"
                                   :step="1"
                                   :disabled="isOnlyShowDetail"
                                   step-strictly></el-input-number>
                </el-form-item>
              </el-tab-pane>
              <el-tab-pane :label="$t('common2.authConfig')"
                           name="authen">
                <el-row>
                  <el-col :span="24">
                    <el-form-item :label="$t('common2.isPublic')">
                      <el-switch v-model="createParam.open"
                                 active-color="#13ce66"
                                 :active-value="true"
                                 :inactive-value="false"
                                 :active-text="$t('setting.open')"
                                 :inactive-text="$t('setting.closeText')"
                                 :disabled="isOnlyShowDetail">
                      </el-switch>
                    </el-form-item>
                  </el-col>
                </el-row>
              </el-tab-pane>
              <el-tab-pane :label="$t('common2.alarmConfig')"
                           name="alarm">
                <el-row>
                  <el-col :span="24">
                    <el-form-item :label="$t('common2.isAlarm')">
                      <el-switch v-model="createParam.alarm"
                                 active-color="#13ce66"
                                 :active-value="true"
                                 :inactive-value="false"
                                 :active-text="$t('setting.open')"
                                 :inactive-text="$t('setting.closeText')"
                                 :disabled="isOnlyShowDetail">
                      </el-switch>
                    </el-form-item>
                  </el-col>
                </el-row>
              </el-tab-pane>
              <el-tab-pane :label="$t('common2.flowControl')"
                           name="flowControl">
                <el-row>
                  <el-col :span="24">
                    <el-form-item :label="$t('common2.isFlowControl')">
                      <el-switch v-model="createParam.flowStatus"
                                 active-color="#13ce66"
                                 :active-value="true"
                                 :inactive-value="false"
                                 :active-text="$t('setting.open')"
                                 :inactive-text="$t('setting.closeText')"
                                 :disabled="isOnlyShowDetail">
                      </el-switch>
                    </el-form-item>
                    <div v-show="createParam.flowStatus">
                      <el-form-item :label="$t('common2.thresholdType')">
                        <el-radio-group size="small"
                                        v-model="createParam.flowGrade"
                                        :disabled="isOnlyShowDetail"
                                        border>
                          <el-radio :label="1">{{ $t('common2.qps') }}</el-radio>
                          <el-radio :label="0">{{ $t('common2.concurrentThreads') }}</el-radio>
                        </el-radio-group>
                      </el-form-item>
                      <el-form-item :label="$t('common2.singleMachineThreshold')">
                        <el-input-number v-model="createParam.flowCount"
                                         size="small"
                                         :step="1"
                                         :disabled="isOnlyShowDetail"
                                         step-strictly></el-input-number>
                      </el-form-item>
                    </div>
                  </el-col>
                </el-row>
              </el-tab-pane>
            </el-tabs>
          </el-form>
        </div>
      </el-col>
    </el-row>

    <el-drawer :title="$t('common2.debug')"
               :visible.sync="showDebugDrawer"
               direction="ltr"
               size="65%"
               :with-header="true"
               @close="handleDebugDrawerClose">
      <el-card>
        <!-- The remembered runs (C3): the last ten, refillable; and the run as a cURL for a real client -->
        <div class="debug-history-bar">
          <span class="debug-history-label">{{ $t('common2.debugHistory') }}</span>
          <el-select v-if="debugHistory.length"
                     v-model="debugHistoryChoice"
                     size="mini"
                     class="debug-history-select"
                     :placeholder="$t('common2.debugHistoryPick')"
                     @change="handleDebugHistoryPick">
            <el-option v-for="(entry, index) in debugHistory"
                       :key="entry.at"
                       :value="index"
                       :label="historyLabel(entry)"></el-option>
          </el-select>
          <span v-else
                class="debug-history-empty">{{ $t('common2.debugHistoryEmpty') }}</span>
          <el-button type="text"
                     size="mini"
                     icon="el-icon-document-copy"
                     class="debug-curl-button"
                     @click="handleCopyCurl">{{ $t('common2.debugCopyCurl') }}</el-button>
        </div>
        <el-row>
          <el-col :span="24">
            <el-table :data="debugParams"
                      :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                      row-key="id"
                      :tree-props="{ children: 'children', hasChildren: 'hasChildren' }"
                      default-expand-all
                      size="mini"
                      border>
              <el-table-column :label="$t('common2.paramName')"
                               min-width="35%">
                <template slot-scope="scope">
                  <el-input v-model="scope.row.name"
                            :disabled="true"
                            type="string"> </el-input>
                </template>
              </el-table-column>
              <el-table-column :label="$t('common2.paramType')"
                               min-width="25%">
                <template slot-scope="scope">
                  <el-select v-model="scope.row.type"
                             :disabled="true">
                    <el-option v-for="(item,index) in paramTypeList"
                               :key="index"
                               :label="item.name"
                               :value="item.value"></el-option>
                  </el-select>
                </template>
              </el-table-column>
              <el-table-column :label="$t('common2.isArray')"
                               min-width="10%">
                <template slot-scope="scope">
                  <el-checkbox v-model="scope.row.isArray"
                               :disabled="true"></el-checkbox>
                </template>
              </el-table-column>
              <el-table-column :label="$t('common2.required')"
                               min-width="10%">
                <template slot-scope="scope">
                  <el-checkbox v-model="scope.row.required"
                               :disabled="true"></el-checkbox>
                </template>
              </el-table-column>
              <el-table-column :label="$t('common2.description')"
                               min-width="25%">
                <template slot-scope="scope">
                  <el-input v-model="scope.row.remark"
                            :disabled="true"
                            type="string"></el-input>
                </template>
              </el-table-column>
              <el-table-column :label="$t('common2.defaultValue')"
                               min-width="50%">
                <template slot-scope="scope">
                  <div v-if="scope.row.isArray">
                    <el-row v-if="scope.row.type=='OBJECT'">
                      <el-input v-model="scope.row.value"
                                :disabled="true"
                                type="string"></el-input>
                    </el-row>
                    <el-row v-else
                            :gutter="24">
                      <div style="display: inline-flex;flex-direction: row ;justify-content: left;align-items: center"
                           v-for="(arrayItemValue,arrayItemIndex) in scope.row.arrayValues"
                           :key="arrayItemIndex">
                        <el-col :span="4"><button @click="delArrayValuesItem(scope.row.arrayValues,arrayItemIndex)">-</button></el-col>
                        <el-col :span="16"><el-input v-model="scope.row.arrayValues[arrayItemIndex]"
                                    :disabled="scope.row.type=='OBJECT'"
                                    type="string"></el-input></el-col>
                      </div>
                      <div style="display: inline-flex;flex-direction: row ;justify-content: left;align-items: center">
                        <el-col :span="4"><button @click="addArrayValuesItem(scope.row)">+</button></el-col>
                      </div>
                    </el-row>
                  </div>
                  <div v-else>
                    <el-input v-model="scope.row.value"
                              :disabled="scope.row.type=='OBJECT'"
                              type="string"></el-input>
                  </div>
                </template>
              </el-table-column>
            </el-table>
          </el-col>
        </el-row>
        <el-row>
          <el-col>
            <el-tooltip effect="dark"
                        :content="$t('common2.objectArrayDebugTip')"
                        placement="bottom">
              <i class='el-icon-question' />
            </el-tooltip>
            <div style="float: right; padding: 25px">
              <el-button type="primary"
                         size="mini"
                         icon="el-icon-arrow-left"
                         @click="handleExecuteDebug">
                {{ $t('common2.executeDebug') }}
              </el-button>
              <!-- The debug session (SCRIPT only): the run's state while it goes, and the way to stop it -->
              <span v-if="debugSessionId && traceState"
                    class="debug-trace-state"
                    :class="'debug-trace-state-' + traceState.toLowerCase()">{{ traceStateText }}</span>
              <el-button v-if="debugSessionId && traceState === 'RUNNING'"
                         type="danger"
                         size="mini"
                         plain
                         icon="el-icon-video-pause"
                         @click="handleStopDebug">
                {{ $t('common2.traceStop') }}
              </el-button>
            </div>
          </el-col>
        </el-row>
        <el-row>
          <el-col :span="24">
            <el-tabs type="border-card">
              <!-- The trace of the run (SCRIPT with a session): the lines it executed, in order, loops folded -->
              <el-tab-pane v-if="debugSessionId"
                           :label="$t('common2.traceTab')">
                <div class="debug-trace-toolbar">
                  <el-radio-group v-model="traceView"
                                  size="mini">
                    <el-radio-button label="trace">{{ $t('common2.traceViewTrace') }}</el-radio-button>
                    <el-radio-button label="log">{{ $t('common2.traceViewLog') }}</el-radio-button>
                  </el-radio-group>
                  <el-select v-if="traceView === 'log'"
                             v-model="logFilter"
                             size="mini"
                             class="debug-trace-filter">
                    <el-option value="all" :label="$t('common2.traceFilterAll')"></el-option>
                    <el-option value="sql" label="SQL"></el-option>
                    <el-option value="print" :label="$t('common2.traceFilterPrint')"></el-option>
                    <el-option value="log" label="log"></el-option>
                    <el-option value="error" :label="$t('common2.traceFilterError')"></el-option>
                  </el-select>
                </div>
                <div v-if="traceTruncated"
                     class="debug-trace-truncated">{{ $t('common2.traceTruncated') }}</div>
                <div v-if="traceView === 'trace'"
                     class="debug-trace-list">
                  <div v-for="row in traceRows"
                       :key="row.key"
                       class="debug-trace-row"
                       :class="{ 'debug-trace-row-active': row.line === traceActiveLine }"
                       @click="handleTraceRowClick(row)">
                    <span class="debug-trace-line">{{ row.line > 0 ? $t('common2.traceLine', { n: row.line }) : '—' }}</span>
                    <span v-if="row.count > 1"
                          class="debug-trace-count">×{{ row.count }}</span>
                    <span v-for="did in row.did"
                          :key="did.seq"
                          class="debug-trace-did"
                          :class="'debug-trace-did-' + did.kind"
                          :title="did.text || did.message">{{ did.kind }}</span>
                  </div>
                  <div v-if="!traceRows.length"
                       class="debug-trace-empty">{{ $t('common2.traceEmpty') }}</div>
                </div>
                <div v-else
                     class="debug-trace-list">
                  <div v-for="entry in traceLog"
                       :key="entry.key"
                       class="debug-trace-log"
                       :class="'debug-trace-did-' + entry.kind">
                    <span class="debug-trace-kind">{{ entry.kind }}</span>
                    <span v-if="entry.kind === 'sql'"
                          class="debug-trace-sql">{{ entry.text }}</span>
                    <span v-if="entry.kind === 'sql'"
                          class="debug-trace-params">[{{ paramsText(entry.params) }}] · {{ entry.costs }} ms</span>
                    <span v-if="entry.kind === 'log'"
                          class="debug-trace-level">{{ entry.level }}</span>
                    <span v-if="entry.kind !== 'sql'"
                          class="debug-trace-text">{{ entry.text }}</span>
                  </div>
                  <div v-if="!traceLog.length"
                       class="debug-trace-empty">{{ $t('common2.traceEmpty') }}</div>
                </div>
              </el-tab-pane>
              <el-tab-pane :label="$t('common2.executeResult')">
                <json-viewer :value="debugResponse"
                             :expand-depth=5
                             copyable
                             boxed
                             sort></json-viewer>
              </el-tab-pane>
              <el-tab-pane :label="$t('common2.executeInfo')">
                <div class="debug-console-log-text">
                  {{debugConsoleLog}}<br />
                </div>
              </el-tab-pane>
              <!-- The script's response decision through resp: shown only when the run made one (SCRIPT engine) -->
              <el-tab-pane v-if="debugHttpResponse"
                           :label="$t('common2.executeResponse')">
                <div class="debug-response-summary">
                  <div><span class="debug-response-label">{{ $t('common2.responseKind') }}</span>{{ debugHttpResponse.kind }}</div>
                  <div><span class="debug-response-label">{{ $t('common2.responseStatus') }}</span>{{ debugHttpResponse.status }}</div>
                  <div v-if="debugHttpResponse.headers && Object.keys(debugHttpResponse.headers).length">
                    <span class="debug-response-label">{{ $t('common2.responseHeaders') }}</span>
                    <span v-for="(value, name) in debugHttpResponse.headers"
                          :key="name" class="debug-response-header">{{ name }}: {{ value }}</span>
                  </div>
                  <div v-if="debugHttpResponse.code !== undefined">
                    <span class="debug-response-label">{{ $t('common2.responseCode') }}</span>{{ debugHttpResponse.code }}
                    <span v-if="debugHttpResponse.message"> — {{ debugHttpResponse.message }}</span>
                  </div>
                  <div v-if="debugHttpResponse.location">
                    <span class="debug-response-label">Location</span>{{ debugHttpResponse.location }}
                  </div>
                  <!-- a download: the file's name and size, never its content -->
                  <div v-if="debugHttpResponse.filename">
                    <span class="debug-response-label">File</span>{{ debugHttpResponse.filename }}
                    <span v-if="debugHttpResponse.size !== undefined"> ({{ debugHttpResponse.size }} bytes)</span>
                  </div>
                  <div v-if="debugHttpResponse.contentType">
                    <span class="debug-response-label">Content-Type</span>{{ debugHttpResponse.contentType }}
                  </div>
                  <pre v-if="debugHttpResponse.body !== undefined && debugHttpResponse.body !== null"
                       class="debug-response-body">{{ debugHttpResponse.body }}</pre>
                  <div v-if="debugHttpResponse.truncated"
                       class="debug-response-truncated">{{ $t('common2.responseTruncated') }}</div>
                </div>
              </el-tab-pane>
            </el-tabs>
          </el-col>
        </el-row>
      </el-card>
    </el-drawer>

    <el-drawer :title="$t('common2.versionList')"
               :visible.sync="showVersionDrawer"
               direction="ltr"
               size="40%"
               :with-header="true">
      <el-card>
        <el-table :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                  :data="versionList"
                  size="small"
                  border>
          <el-table-column :label="$t('common2.version')"
                           min-width="10%">
            <template slot-scope="scope">
              V{{ scope.row.version }}
            </template>
          </el-table-column>
          <el-table-column prop="online"
                           :label="$t('common2.online')"
                           :formatter="boolFormatOnline"
                           min-width="10%"></el-table-column>
          <el-table-column prop="createTime"
                           :label="$t('common2.time')"
                           min-width="30%"> </el-table-column>
          <el-table-column prop="description"
                           :label="$t('common2.description')"
                           show-overflow-tooltip
                           min-width="30%"></el-table-column>
          <el-table-column :label="$t('common2.view')"
                           min-width="10%">
            <template slot-scope="scope">
              <el-link icon="el-icon-view"
                       @click="handleShowVersionDetail(scope.$index, scope.row)"></el-link>
            </template>
          </el-table-column>
          <el-table-column :label="$t('common2.rollback')"
                           min-width="10%">
            <template slot-scope="scope">
              <el-link icon="el-icon-male"
                       v-if="$can('VERSION','U')"
                       @click="handleRevertVersionDetail(scope.$index, scope.row)"></el-link>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </el-drawer>

  </el-card>
</template>

<script>
import multiSqlEditer from '@/components/codeEditer/multiSqlEditer'
import scriptEditer from '@/components/codeEditer/scriptEditer'
import graphqlEditer from '@/components/codeEditer/graphqlEditer'
import urlencode from "urlencode";
import qs from "qs";
import JsonViewer from 'vue-json-viewer';
import { traceRows, logEntries, paramsText, mergeEvents, isTerminal, openStream, POLL_INTERVAL_MS } from '../../utils/debugSession.js'
import { lastParams, saveParams, history as debugHistoryOf, addHistory, applyLastParams, buildCurl } from '../../utils/debugStorage.js'

// The drawer's memory of an API's runs (C3): the names of the two storage calls the page makes, so a test
// can hand in its own through the component options
function rememberDebugRun (rows, apiId) {
  saveParams(apiId, rows)
}

function recordDebugRun (apiId, entry) {
  addHistory(apiId, entry)
}
import { fetchAllPages } from '@/utils/pagedFetch';
import Vue from "vue";

export default {
  name: "common",
  data () {
    return {
      tabActiveName: 'basic',
      groupList: [],
      moduleList: [],
      connectionList: [],
      paramTypeList: [],
      // multipart/form-data (F3): form fields + files, read by the script through req.getFile / req.getFiles
      contentTypes: ['application/x-www-form-urlencoded', 'application/json', 'multipart/form-data'],
      cacheKeyTypeList: [],
      showTree: true,
      editorHeightNum: 300,
      // the post script's editor (F4) is shorter: a transformation, not the query
      postScriptEditorHeight: 200,
      createParam: {
        id: null,
        name: null,
        description: null,
        dataSourceId: null,
        group: null,
        module: null,
        method: null,
        path: null,
        contentType: null,
        engine: 'SQL',
        sqls: [],
        script: '',
        open: false,
        namingStrategy: 'CAMEL_CASE',
        formatMap: null,
        open: false,
        alarm: false,
        dollarAllowed: false,
        scriptTimeoutSeconds: null,
        postScript: null,
        flowStatus: false,
        flowGrade: 1,
        flowCount: 5,
        cacheKeyType: 'NONE',
        cacheKeyExpr: '',
        cacheExpireSeconds: 300,
      },
      showDebugDrawer: false,
      // The prefix of the gateway (from /node/prefix). It stays empty when that cannot be read
      // (gateway not registered, no NODE:R): an address this page made up is worse than none.
      gatewayApiPrefix: '',
      // false until /node/prefix answered, so the "not configured" hint does not flash while
      // the request is still on its way
      gatewayPrefixLoaded: false,
      treeData: [],
      props: {
        label: 'label',
        children: 'children',
        disabled: false,
        isLeaf: false
      },
      tableHints: {},
      keywordHints: [],
      completionCatalog: null,
      inputParams: [],
      inputParamsAreGraphqlFixed: false,
      debugParams: [],
      debugResponse: {},
      debugConsoleLog: "",
      // what the script decided about the response through resp (status / headers / kind / body head);
      // null until a SCRIPT debug run that touched resp answered
      debugHttpResponse: null,
      // the debug session of a SCRIPT run (B2/B3): its events as polled, the cursor, the state, the timer
      debugSessionId: null,
      traceEvents: [],
      traceSeq: 0,
      traceState: null,
      traceTruncated: false,
      // the script templates (round 3, D3): every enabled one for a new API's start, the SCRIPT ones for the editor
      templateChoices: [],
      scriptTemplates: [],
      templateChoice: null,
      scriptTemplateChoice: null,
      traceTimer: null,
      // the trace's SSE stream (round 3, C3): open when a ticket could be had, closed on the terminal state;
      // two failures in a row hand the reading back to the poll
      traceStream: null,
      traceStreamErrors: 0,
      traceView: 'trace',
      logFilter: 'all',
      traceActiveLine: 0,
      // the remembered runs of this API (C3): the last ten, newest first
      debugHistory: [],
      debugHistoryChoice: null,
      outputParams: [],
      responseNamingStrategy: [],
      responseTypeFormat: [],
      showVersionDrawer: false,
      versionList: [],
      showVersionDetail: false,
      viewedVersion: null,
      submitting: false,
      rules: {
        name: [
          {
            required: true,
            message: this.$t('common2.nameCannotEmpty'),
            trigger: "blur"
          }
        ],
        dataSourceId: [
          {
            required: true,
            message: this.$t('common2.datasourceRequired'),
            trigger: "change"
          }
        ],
        group: [
          {
            required: true,
            message: this.$t('common2.groupRequired'),
            trigger: "change"
          }
        ],
        module: [
          {
            required: true,
            message: this.$t('common2.moduleRequired'),
            trigger: "change"
          }
        ],
        method: [
          {
            required: true,
            message: this.$t('common2.methodRequired'),
            trigger: "change"
          }
        ],
        path: [
          {
            required: true,
            message: this.$t('common2.pathRequired'),
            trigger: "blur"
          }
        ],
        contentType: [
          {
            required: true,
            message: this.$t('common2.contentTypeRequired'),
            trigger: "change"
          }
        ],
      },
    }
  },
  props: {
    isOnlyShowDetail: {
      type: Boolean,
      default: false
    }
  },
  computed: {
    traceRows: function () {
      return traceRows(this.traceEvents)
    },
    traceLog: function () {
      return logEntries(this.traceEvents, this.logFilter)
    },
    paramsText: function () {
      return paramsText
    },
    /** The run's state in the page's language; the keys are named here so the lang contract sees them. */
    traceStateText: function () {
      const key = {
        RUNNING: 'common2.traceState_RUNNING',
        DONE: 'common2.traceState_DONE',
        STOPPED: 'common2.traceState_STOPPED',
        FAILED: 'common2.traceState_FAILED'
      }[this.traceState]
      return key ? this.$t(key) : ''
    },
    /**
     * The path can only be typed while creating an interface; on the detail page and once
     * the interface exists (update) it is fixed, so it is shown as a wrapping read-only
     * field rather than a single-line input that clips long paths on small screens.
     */
    isPathEditable () {
      return !this.isOnlyShowDetail && !this.isUpdatePage();
    }
  },
  watch: {
    // the post script's editor is unmounted on the SCRIPT engine: its text is kept before that, so a switch
    // back to SQL or GraphQL finds it again (the watcher runs before the row leaves the page)
    'createParam.engine': function () {
      const editor = this.$refs.postScriptEditer
      if (editor) {
        this.createParam.postScript = editor.queryContent()[0] || null
      }
    }
  },
  components: { multiSqlEditer, scriptEditer, graphqlEditer, JsonViewer },
  methods: {
    /**
     * The post script as the page hands it on (F4): the editor's text on the SQL and GraphQL engines, trimmed to
     * null when blank; on the SCRIPT engine the stored text as it is — the column is never run there, so the page
     * neither clears nor rewrites it.
     */
    postScriptText: function () {
      if (this.createParam.engine === 'SCRIPT') {
        return this.createParam.postScript || null
      }
      const editor = this.$refs.postScriptEditer
      const text = editor ? editor.queryContent()[0] : this.createParam.postScript
      return text && text.trim() ? text : null
    },
    /**
     * Marks a debug run's failure at its script line in the editor that holds that script: the post script's
     * editor when the backend names the post script (F4), else the SCRIPT engine's own. False when there is no
     * such editor to mark.
     */
    markRuntimeErrorAt: function (errorSource, line, message) {
      const editor = errorSource === 'post' ? this.$refs.postScriptEditer
        : (this.createParam.engine === 'SCRIPT' ? this.$refs.scriptEditer : null)
      if (line > 0 && editor && editor.markRuntimeError) {
        editor.markRuntimeError(line, message)
        return true
      }
      return false
    },
    initParamTypeList () {
      this.paramTypeList = [
        { name: this.$t('common2.integer'), value: "LONG" },
        { name: this.$t('common2.float'), value: "DOUBLE" },
        { name: this.$t('common2.string'), value: "STRING" },
        { name: this.$t('common2.date'), value: "DATE" },
        { name: this.$t('common2.time'), value: "TIME" },
        { name: this.$t('common2.boolean'), value: "BOOLEAN" },
        { name: this.$t('common2.object'), value: "OBJECT" }
      ];
    },
    initCacheKeyTypeList () {
      this.cacheKeyTypeList = [
        { name: this.$t('common2.disabled'), value: "NONE" },
        { name: "AUTO", value: "AUTO" },
        { name: "SpEL", value: "SPEL" },
      ];
    },
    uuid: function () {
      var s = [];
      var hexDigits = "0123456789abcdef";
      for (var i = 0; i < 36; i++) {
        s[i] = hexDigits.substr(Math.floor(Math.random() * 0x10), 1);
      }
      s[14] = "4";
      s[19] = hexDigits.substr((s[19] & 0x3) | 0x8, 1);
      s[8] = s[13] = s[18] = s[23] = "-";

      var uuid = s.join("");
      return uuid;
    },
    isUpdatePage: function () {
      if (this.$route.query.id) {
        return true;
      }
      return false;
    },
    /**
     * The templates (round 3, D3): a new API may start from any enabled one; the editor fills from the SCRIPT ones.
     * Reading needs SCRIPT_FUNCTION R — the USER's default — so the choices load for everyone who can see the page.
     */
    loadTemplateChoices: function () {
      this.$http({ method: 'GET', url: '/datapoly/manager/api/v1/script-template/enabled' }).then(res => {
        if (0 === res.data.code && Array.isArray(res.data.data)) {
          this.templateChoices = res.data.data
          this.scriptTemplates = res.data.data.filter(t => t.engine === 'SCRIPT')
        }
      }).catch(() => {
        // no templates reachable: the selects stay empty
      })
    },
    templateParams: function (template) {
      let params = template.params
      if (typeof params === 'string') {
        try {
          params = JSON.parse(params)
        } catch (e) {
          params = []
        }
      }
      return (params || []).map(p => Object.assign({ id: this.uuid() }, p))
    },
    /** Start from a template: the engine, the body, the parameter table and the post script; nothing is saved. */
    applyTemplate: function (id) {
      const template = this.templateChoices.find(t => t.id === id)
      if (!template) {
        return
      }
      this.createParam.engine = template.engine
      this.inputParams = this.templateParams(template)
      this.inputParamsAreGraphqlFixed = false
      this.createParam.postScript = template.postScript || null
      this.$nextTick(() => {
        if (template.engine === 'SCRIPT') {
          this.createParam.script = template.script
          if (this.$refs.scriptEditer) {
            this.$refs.scriptEditer.resetEditor(template.script)
          }
        } else if (template.engine === 'SQL') {
          this.createParam.sqls = [template.script]
          if (this.$refs.sqlEditors) {
            this.$refs.sqlEditors.resetEditor()
          }
        } else {
          this.createParam.script = template.script
          if (this.$refs.graphqlEditer) {
            this.$refs.graphqlEditer.resetEditor(template.script)
          }
        }
        if (this.$refs.postScriptEditer) {
          this.$refs.postScriptEditer.resetEditor(this.createParam.postScript || '')
        }
      })
    },
    /** Fill the script editor's body from a SCRIPT template, asking first when the editor is not empty. */
    fillScriptFromTemplate: function (id) {
      const template = this.scriptTemplates.find(t => t.id === id)
      if (!template) {
        return
      }
      const fill = () => {
        this.createParam.script = template.script
        if (this.$refs.scriptEditer) {
          this.$refs.scriptEditer.resetEditor(template.script)
        }
      }
      const current = this.$refs.scriptEditer ? (this.$refs.scriptEditer.queryContent()[0] || '') : ''
      if (current.trim()) {
        this.$confirm(this.$t('tpl.fillConfirm'), this.$t('tpl.fillScript'), {
          confirmButtonText: this.$t('common.confirm'),
          cancelButtonText: this.$t('common.cancel'),
          type: 'warning'
        }).then(fill).catch(() => {
          this.scriptTemplateChoice = null
        })
      } else {
        fill()
      }
    },
    /** The page's recipe as a new template (D3): stashed for the template page, which opens on it. */
    saveAsTemplate: function () {
      let script = ''
      if (this.createParam.engine === 'SCRIPT') {
        script = this.$refs.scriptEditer ? (this.$refs.scriptEditer.queryContent()[0] || '') : this.createParam.script
      } else if (this.createParam.engine === 'SQL') {
        script = this.$refs.sqlEditors ? this.$refs.sqlEditors.queryContent().join('\n;\n') : (this.createParam.sqls || []).join('\n;\n')
      } else {
        script = this.$refs.graphqlEditer ? (this.$refs.graphqlEditer.queryContent()[0] || '') : this.createParam.script
      }
      let postScript = null
      if (this.createParam.engine !== 'SCRIPT' && this.$refs.postScriptEditer) {
        postScript = this.$refs.postScriptEditer.queryContent()[0] || null
      }
      window.sessionStorage.setItem('dp.template.prefill', JSON.stringify({
        engine: this.createParam.engine,
        script: script,
        params: this.inputParams.map(p => ({
          name: p.name, type: p.type, location: p.location, isArray: p.isArray, required: p.required,
          defaultValue: p.defaultValue, remark: p.remark, validationRegex: p.validationRegex || null, validationExpr: p.validationExpr || null
        })),
        postScript: postScript
      }))
      this.$message(this.$t('tpl.saved'))
      this.$router.push({ path: '/interface/template/detail', query: { prefill: '1' } })
    },
    applyAssignmentDetail: function (detail) {
      let mergedFormatMap = this.mergeFormatMap(detail.formatMap);
      this.createParam = {
        id: detail.id,
        name: detail.name,
        description: detail.description,
        method: detail.method,
        path: detail.path,
        contentType: detail.contentType,
        open: detail.open,
        group: detail.groupId,
        module: detail.moduleId,
        dataSourceId: detail.datasourceId,
        engine: detail.engine,
        sqls: [],
        script: "",
        namingStrategy: detail.namingStrategy,
        formatMap: mergedFormatMap,
        open: detail.open,
        alarm: detail.alarm,
        dollarAllowed: detail.dollarAllowed === true,
        scriptTimeoutSeconds: detail.scriptTimeoutSeconds || null,
        postScript: detail.postScript || null,
        flowStatus: detail.flowStatus,
        flowGrade: detail.flowGrade,
        flowCount: detail.flowCount,
        cacheKeyType: detail.cacheKeyType,
        cacheKeyExpr: detail.cacheKeyExpr,
        cacheExpireSeconds: detail.cacheExpireSeconds,
      }
      this.inputParams = []
      if (detail.params) {
        this.inputParams = detail.params
        for (let item of this.inputParams) {
          if (!item.id) {
            Vue.set(item, 'id', this.uuid());
          }
        }
      }
      this.outputParams = detail.outputs || [];
      // the post script's editor (F4): mounted already when the engine is SQL, and then reset; mounted by the
      // engine switch above otherwise, reading content at that time
      if (this.$refs.postScriptEditer) {
        this.$refs.postScriptEditer.resetEditor(this.createParam.postScript || '')
      }

      if (detail.sqlList && detail.sqlList.length > 0) {
        if (this.createParam.engine === 'SQL') {
          if (this.$refs.sqlEditors) {
            this.$refs.sqlEditors.resetEditor();
          }
          this.createParam.sqls = detail.sqlList.map(obj => obj['sqlText'])
        } else if (this.createParam.engine === 'GRAPHQL') {
          this.createParam.script = detail.sqlList[0].sqlText
          if (this.$refs.graphqlEditer) {
            this.$refs.graphqlEditer.resetEditor(this.createParam.script)
          }
        } else {
          this.createParam.script = detail.sqlList[0].sqlText
          if (this.$refs.scriptEditer) {
            this.$refs.scriptEditer.resetEditor(this.createParam.script)
          }
        }
      }
    },
    loadAssignmentDetail: function () {
      if (!this.isUpdatePage()) {
        return;
      }
      this.$http.get(
        "/datapoly/manager/api/v1/assignment/detail/" + this.$route.query.id
      ).then(res => {
        if (0 === res.data.code) {
          this.showTree = false;
          let detail = res.data.data;
          this.applyAssignmentDetail(detail);
        } else {
          if (res.data.message) {
            alert(this.$t('common2.queryFailed') + res.data.message);
          }
        }
      });
    },
    loadConnections: function () {
      this.connectionList = [];
      this.$http({
        method: "GET",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/datasource/list/name",
      }).then(
        res => {
          if (0 === res.data.code) {
            this.connectionList = res.data.data || [];
          } else {
            if (res.data.message) {
              alert(this.$t('common2.loadDataFailed') + res.data.message);
              this.connectionList = [];
            }
          }
        }
      );
    },
    loadGroups: function () {
      this.groupList = [];
      // page by page: the endpoint clamps a page to 1000 rows, so one "everything" request
      // silently left every group beyond that line out of the dropdown (utils/pagedFetch.js)
      fetchAllPages(this.$http, {
        url: "/datapoly/manager/api/v1/group/listAll",
        data: { searchText: null }
      }).then(
        res => {
          if (0 === res.data.code) {
            this.groupList = res.data.data || [];
          } else {
            if (res.data.message) {
              alert(this.$t('common2.loadDataFailed') + res.data.message);
              this.groupList = [];
            }
          }
        }
      );
    },
    loadModules: function () {
      this.moduleList = [];
      fetchAllPages(this.$http, {
        url: "/datapoly/manager/api/v1/module/listAll",
        data: { searchText: null }
      }).then(
        res => {
          if (0 === res.data.code) {
            this.moduleList = res.data.data || [];
          } else {
            if (res.data.message) {
              alert(this.$t('common2.loadDataFailed') + res.data.message);
              this.moduleList = [];
            }
          }
        }
      );
    },
    loadGateway: function () {
      // A read that fails leaves nothing behind: whatever was there before (a prefix of an
      // earlier read) is dropped first, so the address is empty rather than out of date
      this.gatewayApiPrefix = "";
      this.gatewayPrefixLoaded = false;
      this.$http({
        method: "GET",
        url: "/datapoly/manager/api/v1/node/prefix"
      }).then(
        res => {
          this.gatewayPrefixLoaded = true;
          if (0 === res.data.code) {
            if (res.data.data && typeof res.data.data === 'string') {
              this.gatewayApiPrefix = res.data.data;
            }
          } else {
            if (res.data.message) {
              alert(this.$t('common2.loadDataFailed') + res.data.message);
            }
          }
        }
      ).catch(() => {
        // no answer at all: the address stays empty, and the hint says so
        this.gatewayPrefixLoaded = true;
      });
    },
    loadKeywordHints: function () {
      this.$http.get(
        "/datapoly/manager/api/v1/assignment/completions"
      ).then(res => {
        if (0 === res.data.code) {
          // { items, modules, snippets }: the flat list the editor always read, and the structured
          // modules for the completion after a module's dot
          this.completionCatalog = res.data.data;
          this.keywordHints = Array.isArray(res.data.data) ? res.data.data : (res.data.data.items || []);
        }
      });
    },
    loadResponseNamingStrategy: function () {
      this.$http.get(
        "/datapoly/manager/api/v1/assignment/response-naming-strategy"
      ).then(res => {
        if (0 === res.data.code) {
          this.responseNamingStrategy = res.data.data;
        }
      });
    },
    loadResponseTypeFormat: function () {
      return this.$http.get(
        "/datapoly/manager/api/v1/assignment/response-type-format"
      ).then(res => {
        if (0 === res.data.code) {
          this.responseTypeFormat = res.data.data;
          if (!this.createParam.formatMap) {
            this.createParam.formatMap = res.data.data;
          }
        }
      });
    },
    mergeFormatMap: function (existingFormatMap) {

      if (!existingFormatMap || existingFormatMap.length === 0) {
        return this.responseTypeFormat || [];
      }

      if (!this.responseTypeFormat || this.responseTypeFormat.length === 0) {
        return existingFormatMap;
      }

      const merged = [...this.responseTypeFormat];
      const existingMap = {};

      existingFormatMap.forEach(item => {
        existingMap[item.key] = item.value;
      });

      merged.forEach(item => {
        if (existingMap.hasOwnProperty(item.key)) {
          item.value = existingMap[item.key];
        }
      });
      return merged;
    },
    loadTreeData: function () {
      if (this.createParam.dataSourceId && this.createParam.dataSourceId > 0 && this.showTree) {
        // The tree is rebuilt from its root here (another data source chosen, the metadata view
        // reopened): the names it collected before belong to the tree that is gone. Expanding a
        // schema of the same name in the new one appended them all a second time.
        this.tableHints = {}
        if (this.$refs.sqlEditors) {
          this.$refs.sqlEditors.setTableHints(this.tableHints)
        }
        this.treeData = []
        // the answer belongs to the data source it was asked for: another one chosen meanwhile, it is dropped
        const dsId = this.createParam.dataSourceId;
        setTimeout(() => {
          this.$http({
            method: "GET",
            url: "/datapoly/manager/api/v1/datasource/schemas/get/" + dsId
          }).then(
            res => {
              if (dsId !== this.createParam.dataSourceId) {
                return;
              }
              if (0 === res.data.code) {
                for (let element of res.data.data) {
                  let obj = new Object();
                  obj['label'] = element;
                  obj['parent'] = null;
                  obj['value'] = element;
                  obj['hasChild'] = true;
                  obj['type'] = 'DATABASE';
                  this.treeData.push(obj);
                }
              } else {
                this.$alert(this.$t('common2.loadFailed') + res.data.message, this.$t('common2.dataLoadFailed'));
              }
            }
          ).catch(() => {
            if (dsId !== this.createParam.dataSourceId) {
              return;
            }
            // The root level is not lazy-loaded, so no node is waiting on a resolve here: the
            // tree stays as it was left before the request, i.e. empty
            this.treeData = [];
          });
        }, 500);
      }
    },
    loadNode: function (node, resolve) {
      setTimeout(() => {
        if (node.level === 1) {
          let tableView = [
            {
              'label': this.$t('common2.typeTable'),
              'parent': this.createParam.dataSourceId,
              'value': node.label,
              'hasChild': true,
              'type': 'TABLE',
            },
            {
              'label': this.$t('common2.typeView'),
              'parent': this.createParam.dataSourceId,
              'value': node.label,
              'hasChild': true,
              'type': 'VIEW',
            }
          ]
          resolve(tableView);
        } else if (node.level === 2) {
          this.loadTablesList(resolve, this.createParam.dataSourceId, node.data.value, node.data.type)
        } else if (node.level === 3) {
          this.loadColumnList(resolve, this.createParam.dataSourceId, node.data.value, node.data.label)
        } else {
          resolve([]);
        }
      }, 500);
    },
    loadTablesList: function (resolve, id, schema, type) {
      var tableType = 'VIEW' === type ? 'views' : 'tables'
      this.$http({
        method: "GET",
        url: "/datapoly/manager/api/v1/datasource/" + tableType + "/get/" + id + "?schema=" + urlencode(schema)
      }).then(
        res => {
          if (0 === res.data.code) {
            let tableList = []
            let nameList = []
            for (let element of res.data.data) {
              let obj = new Object();
              obj['label'] = element;
              obj['parent'] = id;
              obj['value'] = schema;
              obj['hasChild'] = true;
              obj['type'] = type;
              tableList.push(obj);
              nameList.push(element)
            }

            // A flat list of names: the hint addon reads the entries as strings, and a schema
            // loaded twice (its tables, then its views) merges instead of pushing the whole
            // new array in as one entry
            this.tableHints[schema] = (this.tableHints[schema] || []).concat(nameList)
            if (this.$refs.sqlEditors) {
              this.$refs.sqlEditors.setTableHints(this.tableHints)
            }
            return resolve(tableList);
          } else {
            this.$alert(this.$t('common2.loadFailed') + res.data.message, this.$t('common2.dataLoadFailed'));
            // Nothing to show under this node: resolve anyway, or it keeps spinning
            resolve([]);
          }
        }
      ).catch(() => resolve([]));
    },
    loadColumnList: function (resolve, id, schema, table) {
      this.$http({
        method: "GET",
        url: "/datapoly/manager/api/v1/datasource/columns/get/" + id + "?schema=" + urlencode(schema) + "&table=" + urlencode(table)
      }).then(
        res => {
          if (0 === res.data.code) {
            let columnList = []
            for (let element of res.data.data) {
              let obj = new Object();
              obj['label'] = element.name;
              obj['parent'] = table;
              obj['value'] = element.name;
              obj['hasChild'] = false;
              obj['type'] = element.type;
              columnList.push(obj);
            }
            return resolve(columnList);
          } else {
            this.$alert(this.$t('common2.loadFailed') + res.data.message, this.$t('common2.dataLoadFailed'));
            // Nothing to show under this node: resolve anyway, or it keeps spinning
            resolve([]);
          }
        }
      ).catch(() => resolve([]));
    },
    renderContent (h, { node, data, store }) {
      if (node.level === 1) {
        return (
          <div class="custom-tree-node">
            <i class="iconfont icon-shujuku1"></i>
            <el-tooltip class="item" effect="light" placement="left">
              <div slot="content">{node.label}</div>
              <span>{data.label}</span>
            </el-tooltip>
          </div>
        );
      } else if (node.level === 2) {
        var icon_pic = "iconfont icon-shitu_biaoge";
        if (data.type === 'VIEW') {
          icon_pic = "iconfont icon-viewList"
        }
        return (
          <div class="custom-tree-node">
            <i class={icon_pic}></i>
            <span>{data.label}</span>
          </div>
        );
      } else if (node.level === 3) {
        var icon_pic = "iconfont icon-shitu_biaoge";
        if (data.type === 'VIEW') {
          icon_pic = "iconfont icon-viewList"
        }
        return (
          <div class="custom-tree-node">
            <i class={icon_pic}></i>
            <el-tooltip class="item" effect="light" placement="left">
              <div slot="content">{node.label}</div>
              <span>{data.label}</span>
            </el-tooltip>
          </div>
        );
      } else {
        return (
          <div class="custom-tree-node">
            <i class="el-icon-set-up"></i>
            <el-tooltip class="item" effect="light" placement="left">
              <div slot="content">{data.type}</div>
              <span>{data.label}({data.type})</span>
            </el-tooltip>
          </div>
        );
      }

    },
    handleNodeClick: function () {

    },
    handleHelp: function () {
      const url = 'https://mybatis.org/mybatis-3/zh/dynamic-sql.html';
      window.open(url, '_blank');
    },
    handleGoBack: function () {
      this.$router.go(-1);
    },
    handleShowTree: function () {
      let status = !this.showTree;
      this.showTree = status;
      if (this.showTree) {
        this.loadTreeData();
      }
    },
    handleParseInputParams: function () {
      var currTabSql = this.$refs.sqlEditors.queryCurrentTabSql()
      if (/^\s*$/.test(currTabSql)) {
        alert(this.$t('common2.sqlCannotEmpty'))
        return
      }
      this.$http({
        method: "POST",
        url: "/datapoly/manager/api/v1/assignment/parse",
        data: qs.stringify({
          sql: currTabSql
        }),
      }).then(
        res => {
          if (0 === res.data.code) {
            if (res.data.data && res.data.data.length === 0) {
              this.$alert(this.$t('common2.parseInputEmpty'), this.$t('common2.parseError'),
                {
                  confirmButtonText: this.$t('common.confirm'),
                  type: "error"
                }
              );
              return
            }
            for (let item of res.data.data) {
              if (!this.inputParams.find(i => i.name === item.name)) {
                let type = "STRING";
                let children = [];
                if (item.children) {
                  for (let child of item.children) {
                    children.push(
                      {
                        id: this.uuid(),
                        name: child.name,
                        location: 'REQUEST_BODY',
                        type: "STRING",
                        isArray: child.isArray,
                        required: true,
                        defaultValue: "",
                        remark: "",
                      }
                    );
                    type = "OBJECT";
                  }
                }
                this.inputParams.push(
                  {
                    id: this.uuid(),
                    name: item.name,
                    location: 'REQUEST_BODY',
                    type: type,
                    isArray: item.isArray,
                    required: true,
                    defaultValue: "",
                    remark: "",
                    children: children,
                  }
                )
              }
            };
          } else {
            if (res.data.message) {
              this.$alert(res.data.message, this.$t('common2.parseError'),
                {
                  confirmButtonText: this.$t('common.confirm'),
                  type: "error"
                }
              );
            }
          }
        }
      );
    },
    agreeEngineChange: function () {
      if (this.createParam.engine === 'SCRIPT') {
        this.$refs.scriptEditer.setTableHints(this.completionCatalog || this.keywordHints);
      }
      if (this.createParam.engine === 'GRAPHQL') {
        // GraphQL queries travel in the POST body ({query, variables}); request parameters are fixed
        this.createParam.method = 'POST';
        this.inputParamsAreGraphqlFixed = true;
        this.inputParams = this.graphqlFixedParams();
      } else if (this.inputParamsAreGraphqlFixed) {
        // Only drop the fixed pair when leaving GRAPHQL; SQL/SCRIPT authored params survive switches
        this.inputParamsAreGraphqlFixed = false;
        this.inputParams = [];
      }
    },
    graphqlFixedParams: function () {
      return [
        {
          id: this.uuid(),
          name: 'query',
          location: 'REQUEST_BODY',
          type: 'STRING',
          isArray: false,
          required: true,
          defaultValue: '',
          remark: this.$t('common2.graphqlQueryParam'),
          children: []
        },
        {
          id: this.uuid(),
          name: 'variables',
          location: 'REQUEST_BODY',
          type: 'OBJECT',
          isArray: false,
          required: false,
          defaultValue: '',
          remark: this.$t('common2.graphqlVariablesParam'),
          children: []
        }
      ]
    },
    handleAddInputParams: function () {
      this.inputParams.push(
        {
          id: this.uuid(),
          name: "",
          location: 'REQUEST_BODY',
          type: "STRING",
          isArray: false,
          required: true,
          defaultValue: "",
          remark: ""
        }
      )
    },
    handleAddPagableParams: function () {
      var add = false
      if (!this.inputParams.find(item => item.name === 'apiPageNum')) {
        add = true
        this.inputParams.push(
          {
            id: this.uuid(),
            name: "apiPageNum",
            type: "LONG",
            location: 'REQUEST_FORM',
            isArray: false,
            required: true,
            defaultValue: "1",
            remark: this.$t('common2.pageNum')
          }
        );
      }
      if (!this.inputParams.find(item => item.name === 'apiPageSize')) {
        add = true
        this.inputParams.push(
          {
            id: this.uuid(),
            name: "apiPageSize",
            type: "LONG",
            location: 'REQUEST_FORM',
            isArray: false,
            required: true,
            defaultValue: "10",
            remark: this.$t('common2.pageSize')
          },
        )
      }
      if (!add) {
        this.$alert(this.$t('common2.pageParamsExist'), this.$t('common.warning'),
          {
            confirmButtonText: this.$t('common.confirm'),
            type: "info"
          }
        );
      }
    },
    shouldInputShowOption: function (item, row) {
      if (this.getInputParamsParentRow(row)) {
        return item.value != 'OBJECT';
      }
      return true;
    },
    getInputParamsParentRow: function (childRow) {
      for (const row of this.inputParams) {
        if (row.children && row.children.includes(childRow)) {
          return row;
        }
      }
      return null;
    },
    deleteInputParamsItem: function (idx, row) {
      const index = this.inputParams.indexOf(row);
      if (index !== -1) {
        this.inputParams.splice(index, 1);
      } else {
        this.deleteInputSubParamsItem(idx, row);
      }
    },
    deleteInputSubParamsItem: function (index, childRow) {
      const parentRow = this.getInputParamsParentRow(childRow);
      if (parentRow) {
        const childIndex = parentRow.children.indexOf(childRow);
        if (childIndex !== -1) {
          parentRow.children.splice(childIndex, 1);
        } else {
          console.warn('Child not found');
        }
      }
    },
    addInputSubParamsItem: function (row) {
      const index = this.inputParams.findIndex(item => row == item)
      if (index !== -1) {
        if (!this.inputParams[index].children) {
          Vue.set(this.inputParams[index], 'children', []);
        }
        this.inputParams[index].location = 'REQUEST_BODY';
        this.inputParams[index].type = 'OBJECT';
        this.inputParams[index].children.push(
          {
            id: this.uuid(),
            name: "",
            type: "STRING",
            location: 'REQUEST_BODY',
            isArray: false,
            required: true,
            defaultValue: "",
            remark: ""
          },
        );
      } else {
        row.type = 'STRING';
        this.$alert(this.$t('common2.selectNested'), this.$t('common.warning'),
          {
            confirmButtonText: this.$t('common.confirm'),
            type: "info"
          }
        );
      }
    },
    checkSqlsOrScriptEmpty: function (sqls) {
      if (sqls === null || sqls === undefined || !Array.isArray(sqls) || sqls.length === 0 || sqls.includes('')) {
        return true
      }
      for (let str of sqls) {
        if (str === null || str === undefined || str.trim() === '' || str.trim().length === 0) {
          return true
        }
      }
      return false
    },
    containsDollarSubstitution: function (sqls) {
      const dollarPattern = /\$\{[^}]*\}/;
      return sqls.some(sql => dollarPattern.test(sql || ''));
    },
    handleSave: function () {
      this.validateAndSubmit(false);
    },
    // 快速上线：保存当前草稿 → 以草稿发一个新版本 → 把刚发的版本上线，三步一次点完
    //（与列表页「保存 → 发版 → 快速上线」等价）。发版描述按「快速上线 + 时间」自动生成。
    handleQuickOnline: function () {
      if (this.submitting) {
        return;
      }
      // One click saves the draft, publishes a version and puts it online, so it asks first —
      // the same question the list page's quick online asks
      this.$confirm(
        this.$t('common2.quickOnlineConfirm'),
        this.$t('common.warning'),
        {
          confirmButtonText: this.$t('common.confirm'),
          cancelButtonText: this.$t('common.cancel'),
          type: "warning"
        }
      ).then(() => {
        this.validateAndSubmit(true);
      });
    },
    validateAndSubmit: function (quickOnline) {
      this.$refs.form.validate(valid => {
        if (valid) {
          var sqls = []
          var contentTip = this.$t('common2.checkSqlContent');
          if (this.createParam.engine === 'SQL') {
            sqls = this.$refs.sqlEditors.queryContent()
          } else if (this.createParam.engine === 'SCRIPT') {
            contentTip = this.$t('common2.checkScriptContent');
            sqls = this.$refs.scriptEditer.queryContent()
          } else {
            contentTip = this.$t('common2.checkGraphqlContent');
            sqls = this.$refs.graphqlEditer.queryContent()
          }

          if (!this.createParam.dataSourceId) {
            this.$alert(this.$t('common2.selectDatasourceTip'), this.$t('common2.parseError'),
              {
                confirmButtonText: this.$t('common.confirm'),
                type: "error"
              }
            );
            return
          }

          if (this.checkSqlsOrScriptEmpty(sqls)) {
            this.$alert(contentTip, this.$t('common2.parseError'),
              {
                confirmButtonText: this.$t('common.confirm'),
                type: "error"
              }
            );
          } else if (!this.createParam.dollarAllowed
            && (this.createParam.engine === 'SQL' || this.createParam.engine === 'GRAPHQL')
            && this.containsDollarSubstitution(sqls)) {
            this.$alert(this.$t('common2.dollarNotAllowedTip'), this.$t('common2.parseError'),
              {
                confirmButtonText: this.$t('common.confirm'),
                type: "error"
              }
            );
          } else {
            if (quickOnline) {
              this.handleUpdateSave(sqls, true);
            } else if (this.isUpdatePage()) {
              this.handleUpdateSave(sqls);
            } else {
              this.handleCreateSave(sqls);
            }
          }
        } else {
          alert(this.$t('common2.checkInput'));
        }
      });
    },
    handleCreateSave: function (sqls) {
      this.$http({
        method: "POST",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/create",
        data: JSON.stringify({
          groupId: this.createParam.group,
          moduleId: this.createParam.module,
          datasourceId: this.createParam.dataSourceId,
          name: this.createParam.name,
          description: this.createParam.description,
          method: this.createParam.method,
          contentType: this.createParam.contentType,
          path: this.createParam.path,
          open: this.createParam.open,
          namingStrategy: this.createParam.namingStrategy,
          formatMap: this.createParam.formatMap,
          open: this.createParam.open,
          alarm: this.createParam.alarm,
          dollarAllowed: this.createParam.dollarAllowed,
          scriptTimeoutSeconds: this.createParam.scriptTimeoutSeconds,
          postScript: this.postScriptText(),
          flowStatus: this.createParam.flowStatus,
          flowGrade: this.createParam.flowGrade,
          flowCount: this.createParam.flowCount,
          cacheKeyType: this.createParam.cacheKeyType,
          cacheKeyExpr: this.createParam.cacheKeyExpr,
          cacheExpireSeconds: this.createParam.cacheExpireSeconds,
          engine: this.createParam.engine,
          contextList: sqls,
          params: this.inputParams,
          outputs: this.outputParams
        })
      }).then(
        res => {
          if (0 === res.data.code) {
            this.$router.push({ path: '/interface/list' });
            this.$message(this.$t('common2.addSuccess'));
          } else {
            if (res.data.message) {
              this.$alert(res.data.message, this.$t('common2.parseError'),
                {
                  confirmButtonText: this.$t('common.confirm'),
                  type: "error"
                }
              );
            }
          }
        }
      );
    },
    handleUpdateSave: function (sqls, quickOnline) {
      if (quickOnline) {
        this.submitting = true;
      }
      this.$http({
        method: "POST",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/update",
        data: JSON.stringify({
          id: this.createParam.id,
          groupId: this.createParam.group,
          moduleId: this.createParam.module,
          datasourceId: this.createParam.dataSourceId,
          name: this.createParam.name,
          description: this.createParam.description,
          method: this.createParam.method,
          contentType: this.createParam.contentType,
          path: this.createParam.path,
          open: this.createParam.open,
          namingStrategy: this.createParam.namingStrategy,
          formatMap: this.createParam.formatMap,
          open: this.createParam.open,
          alarm: this.createParam.alarm,
          dollarAllowed: this.createParam.dollarAllowed,
          scriptTimeoutSeconds: this.createParam.scriptTimeoutSeconds,
          postScript: this.postScriptText(),
          flowStatus: this.createParam.flowStatus,
          flowGrade: this.createParam.flowGrade,
          flowCount: this.createParam.flowCount,
          cacheKeyType: this.createParam.cacheKeyType,
          cacheKeyExpr: this.createParam.cacheKeyExpr,
          cacheExpireSeconds: this.createParam.cacheExpireSeconds,
          engine: this.createParam.engine,
          contextList: sqls,
          params: this.inputParams,
          outputs: this.outputParams
        })
      }
      )
      .then(
        res => {
          if (0 === res.data.code) {
            if (quickOnline) {
              this.publishAndDeploy();
              return;
            }
            this.$router.push({ path: '/interface/list' });
            this.$message(this.$t('common2.updateSuccess'));
          } else {
            this.submitting = false;
            if (res.data.message) {
              this.$alert(res.data.message, this.$t('common2.parseError'),
                {
                  confirmButtonText: this.$t('common.confirm'),
                  type: "error"
                }
              );
            }
          }
        },
        () => {
          // 保存已失败：后面的发版/上线都不该再发出，按钮恢复可点
          this.submitting = false;
        }
      );
    },
    publishAndDeploy: function () {
      this.$http({
        method: "PUT",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/publish",
        data: JSON.stringify({
          id: this.createParam.id,
          description: this.defaultPublishDescription()
        })
      }).then(
        res => {
          if (0 === res.data.code) {
            this.deployLatestVersion();
            return;
          }
          this.submitting = false;
          // 草稿已经保存成功，失败只发生在发版这一步，措辞上要让人分得清
          this.$alert(this.$t('common2.quickOnlinePublishFailed') + (res.data.message || ''), this.$t('common2.parseError'),
            {
              confirmButtonText: this.$t('common.confirm'),
              type: "error"
            }
          );
        },
        () => {
          this.submitting = false;
          // 请求没有到达/没有响应时也要说清楚：草稿已保存，版本有没有发出去不确定
          this.$alert(this.$t('common2.quickOnlineNetworkFailed'), this.$t('common2.parseError'),
            {
              confirmButtonText: this.$t('common.confirm'),
              type: "error"
            }
          );
        }
      );
    },
    deployLatestVersion: function () {
      this.$http({
        method: "GET",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/version/list/" + this.createParam.id,
      }).then(
        res => {
          if (0 !== res.data.code) {
            this.submitting = false;
            this.$alert(this.$t('common2.quickOnlineDeployFailed') + (res.data.message || ''), this.$t('common2.parseError'),
              {
                confirmButtonText: this.$t('common.confirm'),
                type: "error"
              }
            );
            return;
          }
          const versions = res.data.data || [];
          if (versions.length === 0) {
            // 发版调用成功了却没有版本回来：不猜版本，明确让用户去确认
            this.submitting = false;
            this.$alert(this.$t('common2.latestVersionMissing'), this.$t('common2.parseError'),
              {
                confirmButtonText: this.$t('common.confirm'),
                type: "error"
              }
            );
            return;
          }
          // 版本列表按 version DESC，首行就是刚发的那个版本
          const latest = versions[0];
          this.$http({
            method: "PUT",
            headers: {
              'Content-Type': 'application/json'
            },
            url: "/datapoly/manager/api/v1/assignment/deploy/" + this.createParam.id + "?commitId=" + latest.commitId,
          }).then(
            deployRes => {
              this.submitting = false;
              if (0 === deployRes.data.code) {
                this.$router.push({ path: '/interface/list' });
                this.$message(this.$t('common2.quickOnlineSuccess') + " V" + latest.version);
              } else {
                this.$alert(this.$t('common2.quickOnlineDeployFailed') + (deployRes.data.message || ''), this.$t('common2.parseError'),
                  {
                    confirmButtonText: this.$t('common.confirm'),
                    type: "error"
                  }
                );
              }
            },
            () => {
              this.submitting = false;
              this.$alert(this.$t('common2.quickOnlineNetworkFailed'), this.$t('common2.parseError'),
                {
                  confirmButtonText: this.$t('common.confirm'),
                  type: "error"
                }
              );
            }
          );
        },
        () => {
          this.submitting = false;
          this.$alert(this.$t('common2.quickOnlineNetworkFailed'), this.$t('common2.parseError'),
            {
              confirmButtonText: this.$t('common.confirm'),
              type: "error"
            }
          );
        }
      );
    },
    defaultPublishDescription: function () {
      const pad = n => (n < 10 ? '0' + n : '' + n);
      const now = new Date();
      return this.$t('common2.quickOnline') + ' '
        + now.getFullYear() + '-' + pad(now.getMonth() + 1) + '-' + pad(now.getDate())
        + ' ' + pad(now.getHours()) + ':' + pad(now.getMinutes()) + ':' + pad(now.getSeconds());
    },
    // ---------------------------------------------------------------- debug session (B2/B3)
    /**
     * A fresh session for the next SCRIPT debug run: opened when the drawer opens, fed by the run, read by the
     * poll while the run goes. One session per run — the server refuses a second run into one — so every
     * execution of the drawer gets its own.
     */
    openDebugSession: function () {
      if (this.createParam.engine !== 'SCRIPT') {
        this.debugSessionId = null
        return Promise.resolve()
      }
      return this.$http({
        method: 'POST',
        url: '/datapoly/manager/api/v1/assignment/debug/session'
      }).then(res => {
        if (0 === res.data.code && res.data.data && res.data.data.sessionId) {
          this.debugSessionId = res.data.data.sessionId
          this.traceEvents = []
          this.traceSeq = 0
          this.traceState = null
          this.traceTruncated = false
          this.traceActiveLine = 0
          this.traceStreamErrors = 0
          // the stream is tried first (round 3, C3); resolved once it is open or given up on, so the run
          // knows whether the poll has to read
          return this.openTraceStream()
        }
        this.debugSessionId = null
      }).catch(() => {
        // no session: the run is a plain debug run, the trace tab stays empty
        this.debugSessionId = null
      })
    },
    /**
     * The trace as a stream: a one-shot ticket (the EventSource carries no session token as a header), then
     * the events as they come. Resolves with the stream, or null when there is none — the poll reads then.
     * On a failure the stream is reopened with a fresh ticket up to twice (resuming after the last seq), then
     * the poll takes over; a closed drawer or another session leaves it alone.
     */
    openTraceStream: function () {
      const sessionId = this.debugSessionId
      if (!sessionId || typeof EventSource !== 'function') {
        return Promise.resolve(null)
      }
      return this.$http({
        method: 'POST',
        url: '/datapoly/manager/api/v1/assignment/debug/session/' + sessionId + '/events/ticket'
      }).then(res => {
        if (this.debugSessionId !== sessionId) {
          return null
        }
        const ticket = res && res.data && res.data.data && res.data.data.ticket
        if (!ticket) {
          return null
        }
        this.traceStream = openStream(sessionId, ticket, this.traceSeq, {
          onEvent: event => {
            if (this.debugSessionId !== sessionId) {
              return
            }
            const merged = mergeEvents(this.traceEvents, { events: [event], seq: event.seq })
            this.traceEvents = merged.events
            this.traceSeq = merged.seq
            this.markTraceEnd()
          },
          onState: state => {
            if (this.debugSessionId !== sessionId) {
              return
            }
            this.traceState = state
            this.markTraceEnd()
            this.closeTraceStream()
          },
          onError: () => {
            if (this.debugSessionId !== sessionId) {
              return
            }
            this.closeTraceStream()
            this.traceStreamErrors += 1
            if (this.traceStreamErrors <= 2) {
              return this.openTraceStream()
            }
            this.pollTrace()
            return null
          }
        })
        return this.traceStream
      }).catch(() => null)
    },
    closeTraceStream: function () {
      if (this.traceStream) {
        this.traceStream.close()
        this.traceStream = null
      }
    },
    /**
     * The poll: every 500 ms (decision ⑤) while the drawer is open and the run is not over, the events
     * after the cursor are merged in; a terminal state ends it. A request that fails ends it too — a poll
     * that keeps failing is not worth the noise.
     */
    pollTrace: function () {
      this.stopTracePoll()
      if (!this.debugSessionId || this.showDebugDrawer === false) {
        return
      }
      const sessionId = this.debugSessionId
      const tick = () => {
        if (this.debugSessionId !== sessionId) {
          return
        }
        this.$http({
          method: 'GET',
          url: '/datapoly/manager/api/v1/assignment/debug/session/' + sessionId + '/events',
          params: { seq: this.traceSeq, limit: 500 }
        }).then(res => {
          if (this.debugSessionId !== sessionId) {
            return
          }
          if (0 === res.data.code && res.data.data) {
            const merged = mergeEvents(this.traceEvents, res.data.data)
            this.traceEvents = merged.events
            this.traceSeq = merged.seq
            this.traceState = merged.state
            this.traceTruncated = this.traceTruncated || merged.truncated
            // the trace follows the run: the last step heard is the line on screen while it runs; when the
            // run is over the failure's line (if any) stays marked, else the last step
            this.markTraceEnd()
            if (isTerminal(this.traceState)) {
              this.stopTracePoll()
              return
            }
          } else {
            this.stopTracePoll()
            return
          }
          this.traceTimer = setTimeout(tick, POLL_INTERVAL_MS)
        }).catch(() => {
          this.stopTracePoll()
        })
      }
      this.traceTimer = setTimeout(tick, 0)
    },
    stopTracePoll: function () {
      if (this.traceTimer) {
        clearTimeout(this.traceTimer)
        this.traceTimer = null
      }
    },
    /** Marks the line in the script editor (the trace's step, or a row the user clicked). */
    highlightTraceLine: function (line) {
      if (this.$refs.scriptEditer && this.$refs.scriptEditer.highlightLine) {
        this.$refs.scriptEditer.highlightLine(line)
        this.traceActiveLine = line > 0 ? line : 0
      }
    },
    handleTraceRowClick: function (row) {
      this.highlightTraceLine(row.line)
    },
    /** The line on screen: the run's failure if it failed, else the last step it took (0 when none). */
    markTraceEnd: function () {
      const lastError = this.traceEvents.filter(e => e.kind === 'error').pop()
      const lastStep = this.traceEvents.filter(e => e.kind === 'step').pop()
      const line = lastError ? lastError.line : (lastStep ? lastStep.line : 0)
      if (line > 0) {
        this.highlightTraceLine(line)
      }
    },
    /** The stop button: the session cancels the run; the poll then sees STOPPED and ends. */
    /** The run answered: the trace is read once more right away so the last events are in, then the poll ends on the terminal state. */
    pollTraceFinal: function () {
      this.stopTracePoll()
      if (!this.debugSessionId) {
        return
      }
      const sessionId = this.debugSessionId
      this.$http({
        method: 'GET',
        url: '/datapoly/manager/api/v1/assignment/debug/session/' + sessionId + '/events',
        params: { seq: this.traceSeq, limit: 2000 }
      }).then(res => {
        if (this.debugSessionId !== sessionId) {
          return
        }
        if (0 === res.data.code && res.data.data) {
          const merged = mergeEvents(this.traceEvents, res.data.data)
          this.traceEvents = merged.events
          this.traceSeq = merged.seq
          this.traceState = merged.state
          this.traceTruncated = this.traceTruncated || merged.truncated
          this.markTraceEnd()
          if (!isTerminal(this.traceState)) {
            // the server has not ended it yet (the run's answer came first): keep reading a little
            this.pollTrace()
          }
        }
      }).catch(() => {
        // the trace stays what it is
      })
    },
    handleStopDebug: function () {
      if (!this.debugSessionId) {
        return
      }
      this.$http({
        method: 'POST',
        url: '/datapoly/manager/api/v1/assignment/debug/session/' + this.debugSessionId + '/stop'
      }).catch(() => {
        // the run may be over already: the poll tells
      })
    },
    /**
     * Cmd/Ctrl-Enter runs the debug when the drawer is open (C4). Nothing while it is closed: the keys keep
     * their meaning elsewhere (a new line in a textarea, a submit in a form). Breakpoints' keys come with
     * the breakpoints, a later version.
     */
    handleDebugShortcut: function (event) {
      if (!this.showDebugDrawer || !event.metaKey && !event.ctrlKey || event.key !== 'Enter' || event.shiftKey || event.altKey) {
        return
      }
      event.preventDefault()
      this.handleExecuteDebug()
    },
    /** A history entry as the dropdown reads: when, how long, how it ended (and where, when it failed). */
    historyLabel: function (entry) {
      const when = new Date(entry.at)
      const pad = n => (n < 10 ? '0' + n : '' + n)
      const time = pad(when.getHours()) + ':' + pad(when.getMinutes()) + ':' + pad(when.getSeconds())
      const outcome = entry.ok
        ? this.$t('common2.debugHistoryOk', { ms: entry.elapsedMs })
        : this.$t('common2.debugHistoryFailed', { ms: entry.elapsedMs, line: entry.errorLine || 0 })
      return time + ' · ' + outcome
    },
    /** A history entry picked: its parameters refill the rows (a row the API no longer has is dropped). */
    handleDebugHistoryPick: function (index) {
      const entry = this.debugHistory[index]
      if (!entry || !entry.params) {
        return
      }
      // a row by name: the stored shape is the drawer's own, so it can replace the row wholesale
      const byName = new Map(entry.params.map(row => [row.name, row]))
      this.debugParams = this.debugParams.map(row => byName.has(row.name) ? Object.assign({}, row, byName.get(row.name), { id: row.id }) : row)
    },
    /** The run as a cURL, on the clipboard; the application token stays a placeholder. */
    handleCopyCurl: function () {
      const curl = buildCurl({
        prefix: this.gatewayApiPrefix,
        path: this.createParam.path,
        method: this.createParam.method,
        params: this.debugParams,
        contentType: this.createParam.contentType
      })
      const done = () => this.$message(this.$t('common2.debugCurlCopied'))
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(curl).then(done, () => this.$alert(curl, this.$t('common2.debugCopyCurl')))
      } else {
        this.$alert(curl, this.$t('common2.debugCopyCurl'))
      }
    },
    /** Closing the drawer: a run still going is stopped, the poll ends, the mark goes. */
    handleDebugDrawerClose: function () {
      if (this.debugSessionId && this.traceState === 'RUNNING') {
        this.handleStopDebug()
      }
      this.stopTracePoll()
      this.closeTraceStream()
      this.highlightTraceLine(0)
      this.debugSessionId = null
    },
    handleDebug: function () {
      this.debugResponse = {}
      this.debugConsoleLog = ""
      this.debugHttpResponse = null
      var sqls = []
      var contentTip = this.$t('common2.checkSqlContent');
      if (this.createParam.engine === 'SQL') {
        sqls = this.$refs.sqlEditors.queryContent()
      } else if (this.createParam.engine === 'SCRIPT') {
        contentTip = this.$t('common2.checkScriptContent');
        sqls = this.$refs.scriptEditer.queryContent()
      } else {
        contentTip = this.$t('common2.checkGraphqlContent');
        sqls = this.$refs.graphqlEditer.queryContent()
      }

      if (!this.createParam.dataSourceId) {
        this.$alert(this.$t('common2.selectDatasourceTip'), this.$t('common2.parseError'),
          {
            confirmButtonText: this.$t('common.confirm'),
            type: "error"
          }
        );
        return
      }

      if (this.checkSqlsOrScriptEmpty(sqls)) {
        this.$alert(contentTip, this.$t('common2.parseError'),
          {
            confirmButtonText: this.$t('common.confirm'),
            type: "error"
          }
        );
      } else {
        this.debugParams = []
        if (this.createParam.engine === 'GRAPHQL') {
          // Fixed debug inputs: the query document plus a variables JSON object sent as text
          this.debugParams = [
            {
              id: this.uuid(),
              name: 'query',
              type: 'STRING',
              isArray: false,
              required: true,
              defaultValue: '',
              remark: this.$t('common2.graphqlQueryParam'),
              value: null,
              arrayValues: [],
              children: []
            },
            {
              id: this.uuid(),
              name: 'variables',
              type: 'STRING',
              isArray: false,
              required: false,
              defaultValue: '',
              remark: this.$t('common2.graphqlVariablesParam'),
              value: null,
              arrayValues: [],
              children: []
            }
          ]
        } else {
          this.inputParams.forEach(item => {
            if (item.children && item.children.length > 0) {
              for (let it of item.children) {
                if (!it.arrayValues) {
                  Vue.set(it, 'arrayValues', []);
                }
              }
            }
            this.debugParams.push(
              {
                id: item.id,
                name: item.name,
                type: item.type,
                isArray: item.isArray,
                required: item.required,
                defaultValue: item.defaultValue,
                remark: item.remark,
                // the declared validations travel with the row: the debug run refuses what the gateway would
                validationRegex: item.validationRegex || null,
                validationExpr: item.validationExpr || null,
                value: null,
                arrayValues: [],
                children: item.children
              },
            )
          })
        }
        // the values of the last run fill the rows the API had then (C3); the rows it gained since keep theirs
        applyLastParams(this.createParam.id, this.debugParams)
        this.debugHistory = debugHistoryOf(this.createParam.id)
        this.debugHistoryChoice = null
        this.showDebugDrawer = true
        // a session for this run (SCRIPT only), opened now so the run can feed it
        this.openDebugSession()
      }
    },
    addArrayValuesItem: function (row) {
      row.arrayValues.push('');
    },
    delArrayValuesItem: function (array, index) {
      array.splice(index, 1);
    },
    handleExecuteDebug: function () {
      var sqls = []
      if (this.createParam.engine === 'SQL') {
        sqls = this.$refs.sqlEditors.queryContent()
      } else if (this.createParam.engine === 'SCRIPT') {
        sqls = this.$refs.scriptEditer.queryContent()
      } else {
        sqls = this.$refs.graphqlEditer.queryContent()
      }

      // the trace is read while the run goes (a session that is still fresh: one run per session, so a
      // second execution of the drawer gets a new one first)
      const startRun = () => {
      this.traceState = this.debugSessionId ? 'RUNNING' : null
      // the stream reads when it is open; the poll otherwise (decision ⑥ A: the stream first, the poll behind it)
      if (!this.traceStream) {
        this.pollTrace()
      }
      // the run is remembered (C3): its parameters now, its outcome when it answers
      const runStartedAt = Date.now()
      const runParams = JSON.parse(JSON.stringify(this.debugParams.map(row => ({
        id: row.id, name: row.name, type: row.type, isArray: row.isArray, required: row.required,
        defaultValue: row.defaultValue, remark: row.remark, validationRegex: row.validationRegex, validationExpr: row.validationExpr,
        value: row.value, arrayValues: row.arrayValues, children: row.children
      }))))
      rememberDebugRun(this.debugParams, this.createParam.id)
      this.$http({
        method: "POST",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/debug",
        data: JSON.stringify({
          dataSourceId: this.createParam.dataSourceId,
          engine: this.createParam.engine,
          namingStrategy: this.createParam.namingStrategy,
          formatMap: this.createParam.formatMap,
          contextList: sqls,
          dollarAllowed: this.createParam.dollarAllowed,
          scriptTimeoutSeconds: this.createParam.scriptTimeoutSeconds,
          postScript: this.postScriptText(),
          paramValues: this.debugParams,
          // the debug session of this run (SCRIPT only): fed by the run, read by the poll
          debugSessionId: this.debugSessionId
        })
      }).then(
        res => {
          // the run is over: whatever the poll has not read yet, the final page has — one last read, then stop
          this.pollTraceFinal()
          const runOk = 0 === res.data.code
          const failure = runOk ? {} : (res.data.data || {})
          recordDebugRun(this.createParam.id, {
            elapsedMs: Date.now() - runStartedAt, ok: runOk, errorLine: runOk ? 0 : (failure.errorLine || 0), params: runParams
          })
          this.debugHistory = debugHistoryOf(this.createParam.id)
          if (runOk) {
            this.debugResponse = res.data.data.answer;
            this.debugConsoleLog = res.data.data.logs;
            // the resp module's decision (A3): only a SCRIPT run that touched resp carries it
            this.debugHttpResponse = res.data.data.response || null;
            let arr = res.data.data.types;
            if (Array.isArray(arr) && arr.length === 0) {
              this.$alert(this.$t('common2.resultSetEmpty'), this.$t('common.warning'),
                {
                  confirmButtonText: this.$t('common.confirm'),
                  type: "info"
                }
              );
            } else {
              var paramNameRemarkMap = new Map();
              for (let one of this.outputParams) {
                paramNameRemarkMap.set(one.name, one.remark);
                if (one.children) {
                  for (let subOne of one.children) {
                    paramNameRemarkMap.set(one.name + "." + subOne.name, subOne.remark);
                  }
                }
              }

              this.outputParams = [];
              for (let item of arr) {
                var remark = item.remark || paramNameRemarkMap.get(item.name);
                if (item.children) {
                  for (let one of item.children) {
                    one.remark = one.remark || paramNameRemarkMap.get(item.name + "." + one.name);
                  }
                }
                this.outputParams.push(
                  {
                    id: item.id,
                    name: item.name,
                    type: item.type,
                    isArray: item.isArray,
                    remark: remark,
                    children: item.children,
                  }
                )
              }
            }
          } else {
            // a run-time failure the backend placed at a script line: the editor holding that script — the
            // SCRIPT engine's own, or the post script's when the backend names it (F4) — marks the line like a
            // compile error, through the lint facet; the alert stays for the message
            if (failure.logs) {
              this.debugConsoleLog = failure.logs;
            }
            this.markRuntimeErrorAt(failure.errorSource, failure.errorLine, res.data.message);
            if (res.data.message) {
              this.$alert(res.data.message, this.$t('common2.parseError'),
                {
                  confirmButtonText: this.$t('common.confirm'),
                  type: "error"
                }
              );
            }
          }
        }
      );
      }
      // a session is for one run: the drawer's second execution opens a fresh one first
      if (this.debugSessionId && this.traceState) {
        this.openDebugSession().then(startRun)
      } else {
        startRun()
      }
    },
    handleAddOutputParams: function () {
      this.outputParams.push(
        {
          name: '',
          type: 'STRING',
          remark: null
        },
      )
    },
    shouldOutputShowOption: function (item, row) {
      if (this.getOutputParamsParentRow(row)) {
        return item.value != 'OBJECT';
      }
      return true;
    },
    getOutputParamsParentRow: function (childRow) {
      for (const row of this.outputParams) {
        if (row.children && row.children.includes(childRow)) {
          return row;
        }
      }
      return null;
    },
    addOutputSubParamsItem: function (row) {
      const index = this.outputParams.findIndex(item => row == item)
      if (index !== -1) {
        if (!this.outputParams[index].children) {
          Vue.set(this.outputParams[index], 'children', []);
        }
        this.outputParams[index].location = 'REQUEST_BODY';
        this.outputParams[index].type = 'OBJECT';
        this.outputParams[index].children.push(
          {
            id: this.uuid(),
            name: "",
            type: "STRING",
            location: 'REQUEST_BODY',
            isArray: false,
            required: true,
            defaultValue: "",
            remark: ""
          },
        );
      } else {
        row.type = 'STRING';
        this.$alert(this.$t('common2.selectNested'), this.$t('common.warning'),
          {
            confirmButtonText: this.$t('common.confirm'),
            type: "info"
          }
        );
      }
    },
    deleteOutputParamsItem: function (idx, row) {
      const index = this.outputParams.indexOf(row);
      if (index !== -1) {
        this.outputParams.splice(index, 1);
      } else {
        this.deleteOutputSubParamsItem(idx, row);
      }
    },
    deleteOutputSubParamsItem: function (index, childRow) {
      const parentRow = this.getOutputParamsParentRow(childRow);
      if (parentRow) {
        const childIndex = parentRow.children.indexOf(childRow);
        if (childIndex !== -1) {
          parentRow.children.splice(childIndex, 1);
        } else {
          console.warn('Child not found');
        }
      }
    },
    handleShowVersionList: function () {
      this.$http({
        method: "GET",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/version/list/" + + this.$route.query.id,
      }).then(res => {
        if (0 === res.data.code) {
          this.versionList = res.data.data;
          this.showVersionDrawer = true;
        } else {
          if (res.data.message) {
            alert(this.$t('service.getVersionListFailed') + res.data.message);
          }
        }
      });
    },
    boolFormatOnline: function (row) {
      if (row.online === true) {
        return this.$t('common.yes');
      } else {
        return "-";
      }
    },
    handleShowVersionDetail: function (index, row) {
      this.showVersionDrawer = false;
      // ?commitId= is the one judge of "a version is being viewed": the commit chosen here is put
      // on the route (id stays), so a refresh keeps showing the snapshot instead of falling back
      // to the draft. One that cannot be read is taken off again by loadVersionSnapshot.
      this.$router.replace({
        path: this.$route.path,
        query: { id: this.$route.query.id, commitId: row.commitId }
      }).catch(() => {
      });
      this.loadVersionSnapshot(row.commitId, true);
    },
    loadVersionSnapshot: function (commitId, notify) {
      this.$http({
        method: "GET",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/version/show/" + commitId,
      }).then(res => {
        if (0 === res.data.code) {
          let version = res.data.data;
          this.applyAssignmentDetail(version.detail);
          this.showTree = false;
          this.viewedVersion = version.version;
          this.showVersionDetail = true;
          if (notify) {
            this.$message(this.$t('common2.switchVersionSuccess') + version.version + this.$t('common2.switchVersionEnd'));
          }
        } else {
          if (res.data.message) {
            alert(this.$t('common2.queryFailed') + res.data.message);
          }
          // a version that cannot be read must not leave the page claiming to show one
          this.leaveVersionView();
          this.loadAssignmentDetail();
        }
      }).catch(() => {
        // no answer at all: the route must not keep naming a version the page cannot show — back
        // to the draft, exactly like the refused snapshot above
        this.leaveVersionView();
        this.loadAssignmentDetail();
      });
    },
    /**
     * A commitId in the route is the interface list's "view this version" entry: the page then shows
     * that snapshot read-only instead of the editable draft (`?id=` alone is the draft). It is read
     * on creation only — a version chosen inside the page (the drawer) puts its commitId on the
     * route itself, see handleShowVersionDetail.
     */
    loadInitialDetail: function () {
      const commitId = Number(this.$route.query.commitId);
      if (commitId > 0) {
        this.loadVersionSnapshot(commitId, false);
        return;
      }
      this.loadAssignmentDetail();
    },
    leaveVersionView: function () {
      this.viewedVersion = null;
      this.showVersionDetail = false;
      // leaving version view drops ?commitId too, so a refresh lands back on the draft
      if (this.$route.query.commitId) {
        this.$router.replace({ path: this.$route.path, query: { id: this.$route.query.id } });
      }
    },
    handleExitShowVersionDetail: function () {
      this.leaveVersionView();
      this.loadAssignmentDetail();
      this.$message(this.$t('common2.exitVersionSuccess'));
    },
    handleRevertVersionDetail: function (index, row) {
      this.$confirm(
        this.$t('common2.confirmRollback') + row.version + this.$t('common2.toVersion'),
        this.$t('common2.rollbackTip'),
        {
          confirmButtonText: this.$t('common.confirm'),
          cancelButtonText: this.$t('common.cancel'),
          type: "warning"
        }
      ).then(() => {
        this.$http({
          method: "POST",
          headers: {
            'Content-Type': 'application/json'
          },
          url: "/datapoly/manager/api/v1/version/revert/" + this.$route.query.id + "?commitId=" + row.commitId,
        }).then(res => {
          if (0 === res.data.code) {
            this.showVersionDrawer = false;
            // a rollback rewrites the draft, so what the form shows from here on is the draft, not the version
            this.leaveVersionView();
            this.loadAssignmentDetail();
            this.$message(this.$t('common2.rollbackSuccess'));
          } else {
            if (res.data.message) {
              alert(this.$t('common2.rollbackFailed') + res.data.message);
            }
          }
        });
      });
    }
  },
  async created () {
    this.initParamTypeList();
    this.initCacheKeyTypeList();
    await this.loadResponseTypeFormat();
    this.loadInitialDetail();
    this.loadConnections();
    this.loadGroups();
    this.loadModules();
    this.loadGateway();
    this.loadKeywordHints();
    this.loadTreeData();
    this.loadResponseNamingStrategy();
    this.loadTemplateChoices();
    // Cmd/Ctrl-Enter runs the debug while the drawer is open (C4); Cmd/Ctrl-S validates in the script editor
    document.addEventListener('keydown', this.handleDebugShortcut)
  },
  beforeDestroy () {
    document.removeEventListener('keydown', this.handleDebugShortcut)
    this.stopTracePoll()
    this.closeTraceStream()
  },
}
</script>

<style scoped>
.el-card {
  width: 100%;
  height: 100%;
  overflow: auto;
}

.tip-content {
  font-size: 12px;
}

.name-mapper-table,
.name-mapper-table table tr th,
.name-mapper-table table tr td {
  border-collapse: collapse;
  border: 1px solid var(--dp-border);
  width: 100%;
}

.el-descriptions__body
  .el-descriptions__table
  .el-descriptions-row
  .el-descriptions-item__label {
  min-width: 20px;
  max-width: 60px;
}

.custom-tree-node span {
  font-size: 12px;
}

.el-col .el-select {
  width: 98%;
}
.el-tree {
  overflow: auto;
}
.el-tree-node__content {
  height: 20px;
}
.el-drawer__wrapper {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
  overflow: hidden;
  margin: 0;
}
/deep/ .el-input.is-disabled .el-input__inner {
  color: var(--dp-text-muted) !important;
}
/deep/.el-table .cell {
  box-sizing: border-box;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: normal;
  word-break: break-all;
  line-height: 23px;
  padding-right: 10px;
  display: flex;
  flex-direction: row;
}
/deep/.el-table
  .cell
  .el-checkbox__input.is-disabled.is-checked
  .el-checkbox__inner {
  background-color: var(--dp-primary);
  border-color: var(--dp-border-strong);
}

.debug-history-bar {
  display: flex;
  align-items: center;
  margin-bottom: 8px;
  font-size: 12px;
}

.debug-history-label {
  color: var(--dp-text-secondary);
  margin-right: 8px;
}

.debug-history-select {
  width: 320px;
}

.debug-history-empty {
  color: var(--dp-text-secondary);
}

.debug-curl-button {
  margin-left: auto;
  padding: 0;
}

.debug-trace-state {
  margin: 0 10px;
  line-height: 28px;
  font-size: 12px;
}

.debug-trace-state-running { color: var(--dp-text-secondary); }
.debug-trace-state-done { color: #19be6b; }
.debug-trace-state-stopped { color: #e6a23c; }
.debug-trace-state-failed { color: #ed4014; }

.debug-trace-toolbar {
  display: flex;
  align-items: center;
  margin-bottom: 6px;
}

.debug-trace-filter {
  margin-left: 10px;
  width: 140px;
}

.debug-trace-truncated {
  margin-bottom: 6px;
  padding: 4px 8px;
  font-size: 12px;
  border-radius: 3px;
  color: #e6a23c;
  background: rgba(230, 162, 60, 0.12);
}

.debug-trace-list {
  max-height: 420px;
  overflow: auto;
  font-family: var(--dp-font-code, monospace);
  font-size: 12px;
}

.debug-trace-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 2px 6px;
  cursor: pointer;
  border-radius: 3px;
}

.debug-trace-row:hover,
.debug-trace-row-active {
  background: var(--dp-bg-inset);
}

.debug-trace-line {
  min-width: 64px;
  color: var(--dp-text-primary);
}

.debug-trace-count {
  color: #2d8cf0;
  font-weight: 600;
}

.debug-trace-did {
  padding: 0 5px;
  border-radius: 3px;
  font-size: 11px;
  color: var(--dp-text-secondary);
  background: var(--dp-bg-inset);
}

.debug-trace-did-sql { color: #2d8cf0; }
.debug-trace-did-print { color: #19be6b; }
.debug-trace-did-log { color: #e6a23c; }
.debug-trace-did-error { color: #ed4014; }

.debug-trace-log {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 2px 6px;
  border-bottom: 1px solid var(--dp-border, rgba(127, 127, 127, 0.15));
}

.debug-trace-kind {
  min-width: 44px;
  color: var(--dp-text-secondary);
}

.debug-trace-level { min-width: 40px; }
.debug-trace-sql { flex: 1; white-space: pre-wrap; word-break: break-all; }
.debug-trace-params { color: var(--dp-text-secondary); white-space: nowrap; }
.debug-trace-text { flex: 1; white-space: pre-wrap; word-break: break-all; }
.debug-trace-empty { padding: 8px; color: var(--dp-text-secondary); }

.debug-response-summary {
  font-family: var(--dp-font-code, monospace);
  font-size: 12px;
  line-height: 1.8;
  color: var(--dp-text-primary);
  word-break: break-all;
}

.debug-response-label {
  display: inline-block;
  min-width: 90px;
  color: var(--dp-text-secondary);
}

.debug-response-header {
  display: inline-block;
  margin-right: 12px;
  padding: 0 6px;
  border-radius: 3px;
  background: var(--dp-bg-inset);
}

.debug-response-body {
  margin: 6px 0 0;
  padding: 8px;
  max-height: 320px;
  overflow: auto;
  white-space: pre-wrap;
  background: var(--dp-bg-inset);
  border-radius: 4px;
}

.debug-response-truncated {
  margin-top: 4px;
  font-size: 12px;
  color: var(--dp-text-secondary);
}

.debug-console-log-text {
  white-space: pre-line;
}

/* Read-only look of a disabled input, except the value wraps over as many lines as it
   needs instead of running off the right edge (the path's tail used to be clipped). */
.interface-path-readonly {
  min-height: 28px;
  padding: 3px 10px;
  background-color: var(--dp-bg-inset);
  border: 1px solid var(--dp-border-strong);
  border-radius: 4px;
  color: var(--dp-text-secondary);
  font-family: Menlo, Consolas, "Courier New", monospace;
  font-size: 12px;
  line-height: 20px;
  word-break: break-all;
  white-space: normal;
  user-select: text;
}

.interface-path-readonly__prefix {
  color: var(--dp-text-muted);
}

.interface-path-hint {
  color: var(--dp-warning);
  font-size: 12px;
  line-height: 18px;
}
</style>
