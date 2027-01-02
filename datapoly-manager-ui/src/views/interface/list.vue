<template>
  <div>
    <el-card>
      <div class="assignment-list-top">
        <div class="left-search-input">
          <el-select v-model="statusFilter"
                     size="mini"
                     style="width:12%"
                     :placeholder="$t('interface.filterByStatus')"
                     @change="handleStatusFilterChange">
            <el-option :label="$t('interface.all')"
                       value="ALL"></el-option>
            <el-option :label="$t('interface.developing')"
                       value="DEVELOPING"></el-option>
            <el-option :label="$t('interface.online')"
                       value="ONLINE"></el-option>
          </el-select>
          <el-select v-model="groupId"
                     size="mini"
                     :clearable="true"
                     style="width:15%"
                     :placeholder="$t('interface.selectGroup')">
            <el-option v-for="(item,index) in groupLists"
                       :key="index"
                       :label="item.name"
                       :value="item.id"></el-option>
          </el-select>
          <el-select v-model="moduleId"
                     size="mini"
                     :clearable="true"
                     style="width:15%"
                     :placeholder="$t('interface.selectModule')">
            <el-option v-for="(item,index) in moduleLists"
                       :key="index"
                       :label="item.name"
                       :value="item.id"></el-option>
          </el-select>
          <el-select v-model="open"
                     size="mini"
                     :clearable="true"
                     style="width:10%"
                     :placeholder="$t('interface.isPublic')">
            <el-option :key=true
                       :label="$t('common.yes')"
                       :value=true></el-option>
            <el-option :key=false
                       :label="$t('common.no')"
                       :value=false></el-option>
          </el-select>
          <el-select v-model="dollarAllowed"
                     size="mini"
                     :clearable="true"
                     style="width:10%"
                     :placeholder="$t('interface.dollarAllowed')">
            <el-option :key=true
                       :label="$t('common.yes')"
                       :value=true></el-option>
            <el-option :key=false
                       :label="$t('common.no')"
                       :value=false></el-option>
          </el-select>
          <el-input :placeholder="$t('interface.searchByName')"
                    size="mini"
                    v-model="keyword"
                    :clearable=true
                    style="width:15%"
                    @change="searchByKeyword">
          </el-input>
          <el-button type="primary"
          <!-- Content search (A6): the keyword is looked for in the script / SQL / GraphQL texts of every
               API; the hits are listed in a panel above the table, next to the name/path filter -->
          <el-input :placeholder="$t('interface.searchByContent')"
                    size="mini"
                    v-model="contentKeyword"
                    :clearable=true
                    :maxlength="200"
                    style="width:15%"
                    @change="searchByKeyword">
          </el-input>
          <el-select v-model="contentEngine"
                     size="mini"
                     clearable
                     :placeholder="$t('interface.searchByContentEngine')"
                     style="width:10%"
                     @change="searchByKeyword">
            <el-option :key="'cs-script'" :label="'SCRIPT'" :value="'SCRIPT'"></el-option>
            <el-option :key="'cs-sql'" :label="'SQL'" :value="'SQL'"></el-option>
            <el-option :key="'cs-graphql'" :label="'GraphQL'" :value="'GRAPHQL'"></el-option>
          </el-select>
          <el-button type="primary"
                     size="mini"
                     icon="el-icon-search"
                     @click="handleSearch">{{ $t('common.search') }}</el-button>
        </div>
        <div class="right-button-group">
          <!-- Toolbar actions that do not need a button of their own live in this menu; only
               新建接口 stays outside. The menu is appended to body (el-dropdown's default),
               so the switch inside it is not affected by the card's overflow. -->
          <el-dropdown trigger="click"
                       placement="bottom-end"
                       @command="handleToolbarCommand">
            <el-button type="warning"
                       size="mini"
                       plain
                       icon="el-icon-more">{{ $t('interface.more') }}</el-button>
            <el-dropdown-menu slot="dropdown">
              <el-dropdown-item v-if="$can('SYSTEM_PARAM','U')"
                                class="doc-switch-item">
                <span class="doc-switch-label"
                      @click.stop="handleApiDocToggle">{{ $t('interface.docSwitch') }}</span>
                <span class="doc-switch-control">
                  <span class="doc-switch-state">{{ apiDocStatus ? $t('interface.docOn') : $t('interface.docOff') }}</span>
                  <el-switch v-model="apiDocStatus"
                             active-color="#13ce66"
                             inactive-color="#ff4949"
                             :active-value=true
                             :inactive-value=false
                             @click.native.stop
                             @change="hanldeSwitchApiDoc()">
                  </el-switch>
                </span>
              </el-dropdown-item>
              <el-dropdown-item command="export"
                                icon="el-icon-download"
                                :disabled="isSelected"
                                divided>{{ $t('interface.export') }}</el-dropdown-item>
              <el-dropdown-item v-if="$can('API','C')"
                                command="import"
                                icon="el-icon-upload2">{{ $t('interface.import') }}</el-dropdown-item>
              <el-dropdown-item command="onlineDoc"
                                icon="el-icon-document-add"
                                :disabled="apiDocStatus==false">{{ $t('interface.onlineDoc') }}</el-dropdown-item>
            </el-dropdown-menu>
          </el-dropdown>
          <el-button v-if="$can('API','C')" type="primary"
                     size="mini"
                     icon="el-icon-document-add"
                     @click="handleCreate">{{ $t('interface.newInterface') }}</el-button>
        </div>
      </div>

      <!-- The content hits: one row per matching script/SQL text, the first matching line and its head.
           Clicking a row opens the API's detail. Empty until a content keyword was searched. -->
      <el-card v-if="contentHits && contentHits.length"
               class="content-hits"
               shadow="never"
               :body-style="{ padding: '8px 12px' }">
        <div slot="header"
             class="content-hits-header">
          <span>{{ $t('interface.contentHits', { n: contentHits.length }) }}</span>
          <el-button type="text"
                     size="mini"
                     @click="clearContentSearch">{{ $t('common.reset') }}</el-button>
        </div>
        <div v-for="hit in contentHits"
             :key="hit.apiId + ':' + hit.line"
             class="content-hit-row"
             @click="openContentHit(hit)">
          <span class="content-hit-name">{{ hit.name }}</span>
          <span class="content-hit-path">{{ hit.path }}</span>
          <el-tag size="mini"
                  :type="hit.engine === 'SCRIPT' ? 'primary' : 'info'">{{ hit.engine }}</el-tag>
          <span class="content-hit-line">{{ $t('interface.contentHitLine', { n: hit.line }) }}</span>
          <code class="content-hit-snippet">{{ hit.snippet }}</code>
        </div>
      </el-card>

      <el-table :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)',whiteSpace:'nowrap'}"
                :data="tableData"
                size="small"
                @selection-change="handleSelectionChange"
                style="width:100%"
                table-layout="fixed"
                border>
        <el-table-column prop="id"
                         type="selection"
                         width="60"></el-table-column>
        <el-table-column prop="id"
                         :label="$t('interface.id')"
                         width="80"></el-table-column>
        <el-table-column prop="name"
                         :label="$t('interface.name')"
                         show-overflow-tooltip
                         min-width="200">
          <template slot-scope="scope">
            <el-link class="btn-text"
                     type="primary"
                     @click="handleDetail(scope.$index, scope.row)">{{ scope.row.name }}</el-link>
          </template>
        </el-table-column>
        <el-table-column :label="$t('interface.path')"
                         show-overflow-tooltip
                         min-width="300">
          <template slot-scope="scope">
            <el-tag size="medium"
                    class="name-wrapper-tag">{{ scope.row.method }}</el-tag>
            {{ scope.row.path }}
          </template>
        </el-table-column>
        <el-table-column prop="moduleName"
                         :label="$t('interface.module')"
                         show-overflow-tooltip
                         min-width="120"></el-table-column>
        <el-table-column prop="groupName"
                         :label="$t('interface.group')"
                         show-overflow-tooltip
                         min-width="120"></el-table-column>
        <el-table-column :label="$t('interface.engine')"
                         min-width="100">
          <template slot-scope="scope">
            <el-tag size="medium"
                    class="name-wrapper-tag">{{ scope.row.engine }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="status"
                         :label="$t('interface.status')"
                         show-overflow-tooltip
                         min-width="120">
          <template slot-scope="scope">
            <el-tag size="medium"
                    v-if="scope.row.status===true"
                    type="success">{{ $t('interface.online') }} V{{ scope.row.version }}</el-tag>
            <el-tag size="medium"
                    v-else
                    type="info">{{ $t('interface.developing') }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="open"
                         :label="$t('interface.public')"
                         :formatter="boolFormatOpen"
                         show-overflow-tooltip
                         min-width="80"></el-table-column>
        <el-table-column prop="alarm"
                         :label="$t('interface.alarm')"
                         :formatter="boolFormatAlarm"
                         show-overflow-tooltip
                         min-width="80"></el-table-column>
        <el-table-column prop="createTime"
                         :label="$t('interface.createTime')"
                         min-width="180"></el-table-column>
        <!-- Width comes from utils/operationColumn (measured from the buttons, never from
             the room the table happens to have); see that mixin for why min-width is wrong
             here. Only the primary lifecycle action (快速上线/下线) and 编辑 stay on the row —
             上线, 发版, 历史版本 and 删除 live in the 更多 menu — so the column is about 240px
             instead of the ~500px six text buttons need, and the path column keeps its room. -->
        <el-table-column :label="$t('common.operation')"
                         fixed="right"
                         :width="operationColumnWidth">
          <template slot-scope="scope">
            <el-button-group class="interface-row-actions">
              <el-button v-if="$can('API','U') && scope.row.status===false" size="small"
                         type="primary"
                         icon="el-icon-s-promotion"
                         @click="handleQuickOnline(scope.$index, scope.row)"
                         round>{{ $t('interface.quickOnline') }}</el-button>
              <el-button v-if="$can('API','U') && scope.row.status===true" size="small"
                         type="info"
                         icon="el-icon-delete-location"
                         @click="handleOffline(scope.$index, scope.row)"
                         round>{{ $t('interface.goOffline') }}</el-button>
              <el-button v-if="$can('API','U')" size="small"
                         type="warning"
                         icon="el-icon-edit"
                         @click="handleUpdate(scope.$index, scope.row)"
                         round>{{ $t('common.edit') }}</el-button>
              <!-- The menu is appended to body (el-dropdown's default), so it escapes the
                   fixed column's overflow clipping. Its items keep the $can gates the row
                   buttons used to carry. -->
              <el-dropdown trigger="click"
                           placement="bottom-end"
                           @command="command => handleMoreCommand(command, scope.row)">
                <el-button size="small"
                           icon="el-icon-more"
                           round>{{ $t('interface.more') }}</el-button>
                <el-dropdown-menu slot="dropdown">
                  <el-dropdown-item v-if="$can('API','U') && scope.row.status===false"
                                    command="online"
                                    icon="el-icon-timer">{{ $t('interface.goOnline') }}</el-dropdown-item>
                  <el-dropdown-item v-if="$can('API','U')"
                                    command="publish"
                                    icon="el-icon-position">{{ $t('interface.publish') }}</el-dropdown-item>
                  <el-dropdown-item command="history"
                                    icon="el-icon-time">{{ $t('interface.historyVersion') }}</el-dropdown-item>
                  <el-dropdown-item v-if="$can('API','D') && scope.row.status===false"
                                    command="delete"
                                    icon="el-icon-delete"
                                    divided>{{ $t('common.delete') }}</el-dropdown-item>
                </el-dropdown-menu>
              </el-dropdown>
            </el-button-group>
          </template>
        </el-table-column>
      </el-table>
      <div class="page"
           align="right">
        <el-pagination @size-change="handleSizeChange"
                       @current-change="handleCurrentChange"
                       :current-page="currentPage"
                       :page-sizes="[5, 10, 20, 40]"
                       :page-size="pageSize"
                       layout="total, sizes, prev, pager, next, jumper"
                       :total="totalCount"></el-pagination>
      </div>
    </el-card>

    <el-dialog :title="$t('interface.publishNewVersion')"
               :visible.sync="publishDialogVisible"
               :showClose="false"
               width="40%"
               :before-close="handleClose">
      <el-form size="mini"
               status-icon>
        <el-form-item :label="$t('interface.versionDesc')"
                      label-width="120px"
                      :required=true
                      style="width:85%">
          <el-input type="textarea"
                    :autosize="{ minRows: 4, maxRows: 10 }"
                    v-model="publishVersionDesc"
                    auto-complete="off"></el-input>
        </el-form-item>
      </el-form>
      <div slot="footer"
           class="dialog-footer">
        <el-button @click="publishDialogVisible = false">{{ $t('common.cancel') }}</el-button>
        <el-button type="primary"
                   :loading="publishing"
                   @click="handlePublishVersion">{{ $t('interface.publish') }}</el-button>
      </div>
    </el-dialog>

    <el-dialog :title="$t('interface.selectOnlineVersion')"
               :visible.sync="versionDialogVisible"
               :showClose="false"
               width="50%"
               :before-close="handleClose">
      <el-table :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                :data="versions"
                highlight-current-row
                size="mini"
                border>
        <template slot="empty">
          <span>{{ $t('interface.versionEmpty') }}</span>
        </template>
        <el-table-column :label="$t('interface.selectVersion')"
                         min-width="120">
          <template slot-scope="scope">
            <el-radio v-model="selectCommitId"
                      :label="scope.row.commitId">V{{ scope.row.version }}</el-radio>
            <!-- versions come back ordered by version DESC, so the first row is the latest one -->
            <el-tag size="mini"
                    v-if="scope.$index === 0">{{ $t('interface.latest') }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createTime"
                         :label="$t('interface.generateTime')"
                         min-width="180"> </el-table-column>
        <el-table-column prop="description"
                         :label="$t('interface.versionDesc')"
                         show-overflow-tooltip
                         min-width="200"></el-table-column>
      </el-table>
      <div slot="footer"
           class="dialog-footer">
        <el-button @click="versionDialogVisible = false">{{ $t('common.cancel') }}</el-button>
        <el-button type="primary"
                   :disabled="!selectCommitId || selectCommitId <= 0"
                   @click="handleDeploy">{{ $t('interface.deploy') }}</el-button>
      </div>
    </el-dialog>

    <el-dialog :title="$t('interface.historyVersion')"
               :visible.sync="historyDialogVisible"
               :showClose="false"
               width="60%"
               :before-close="handleClose">
      <el-table :header-cell-style="{background:'#eef1f6',color:'#606266'}"
                :data="versions"
                size="mini"
                border>
        <template slot="empty">
          <span>{{ $t('interface.versionEmpty') }}</span>
        </template>
        <el-table-column :label="$t('interface.selectVersion')"
                         min-width="120">
          <template slot-scope="scope">
            V{{ scope.row.version }}
            <!-- versions come back ordered by version DESC, so the first row is the latest one -->
            <el-tag size="mini"
                    v-if="scope.$index === 0">{{ $t('interface.latest') }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="online"
                         :label="$t('interface.versionOnline')"
                         :formatter="formatVersionOnline"
                         min-width="80"></el-table-column>
        <el-table-column prop="createTime"
                         :label="$t('interface.generateTime')"
                         min-width="160"> </el-table-column>
        <el-table-column prop="description"
                         :label="$t('interface.versionDesc')"
                         show-overflow-tooltip
                         min-width="200"></el-table-column>
        <el-table-column :label="$t('common.operation')"
                         min-width="90">
          <template slot-scope="scope">
            <el-link type="primary"
                     icon="el-icon-view"
                     @click="handleViewHistoryVersion(scope.$index, scope.row)">{{ $t('interface.view') }}</el-link>
          </template>
        </el-table-column>
      </el-table>
      <div slot="footer"
           class="dialog-footer">
        <el-button @click="historyDialogVisible = false">{{ $t('common.cancel') }}</el-button>
      </div>
    </el-dialog>

    <el-dialog :title="$t('interface.selectOpenApiDocType')"
               :visible.sync="selectOpenApiDocsDialogVisible"
               :showClose="false"
               width="20%"
               :before-close="handleClose">
      <el-select v-model="selectedOpenApiDocType"
                 size="mini"
                 style="width:95%"
                 :placeholder="$t('interface.selectDocType')">
        <el-option v-for="(item,index) in openApiDocs"
                   :key="index"
                   :label="item.key"
                   :value="item.key"></el-option>
      </el-select>
      <div slot="footer"
           class="dialog-footer">
        <el-button @click="selectOpenApiDocsDialogVisible = false">{{ $t('common.cancel') }}</el-button>
        <el-button type="primary"
                   @click="handleOpenApiDoc">{{ $t('interface.open') }}</el-button>
      </div>
    </el-dialog>

    <!-- The 更多 menu cannot host el-upload, so the import action opens this file picker itself. -->
    <input ref="importInput"
           type="file"
           accept="application/json"
           style="display:none"
           @change="handleImportFileChange">

  </div>
</template>

<script>
import operationColumn from '@/utils/operationColumn'
import { redirectToLoginIfAuthError } from '@/assets/http.js'
import { isPermissionSettled } from '@/utils/permissions'
import { fetchAllPages } from '@/utils/pagedFetch'

export default {
  mixins: [operationColumn],

  data () {
    return {
      // sequence of the latest list request: an answer to an older one is dropped, not shown
      loadRequestId: 0,
      currentPage: 1,
      pageSize: 10,
      totalCount: 2,
      keyword: null,
      // content search (A6): the keyword looked for in the API texts, an optional engine, the hits
      contentKeyword: null,
      contentEngine: null,
      contentHits: [],
      contentHitsRequest: 0,
      groupId: null,
      moduleId: null,
      statusFilter: 'ALL',
      open: null,
      dollarAllowed: null,
      apiDocStatus: true,
      groupLists: [],
      moduleLists: [],
      tableData: [],
      publishDialogVisible: false,
      // a publish is in flight: the publish dialog and quick online refuse a second click meanwhile
      // (two clicks published two identical versions)
      publishing: false,
      publishVersionDesc: '',
      versionDialogVisible: false,
      historyDialogVisible: false,
      selectRowId: 0,
      selectCommitId: 0,
      versions: [],
      openApiDocs: [{ key: "swagger" }, { key: "knife4j" }],
      selectOpenApiDocsDialogVisible: false,
      selectedOpenApiDocType: "swagger",
      isSelected: true,
      idsSelected: [],
    };
  },
  computed: {
    // Whether the permission verdict can be trusted yet (utils/permissions.js is the only
    // judge): on a hard refresh or a direct visit created() runs before the matrix arrives, and
    // can() is merely the default read-only presentation until then
    permissionSettled () {
      return isPermissionSettled()
    }
  },
  watch: {
    permissionSettled (settled) {
      if (settled) {
        this.loadApiDocStatusIfAllowed();
      }
    }
  },
  methods: {
    handleClose (done) {
    },
    loadData: function () {
      // the content hits follow every list reload: the search bar's keyword and the engine
      this.loadContentHits();
      const requestId = ++this.loadRequestId;
      this.$http({
        method: "POST",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/list",
        data: window.JSON.stringify(
          {
            groupId: this.groupId,
            moduleId: this.moduleId,
            online: this.statusFilter === 'ALL' ? null : this.statusFilter === 'ONLINE',
            open: this.open,
            dollarAllowed: this.dollarAllowed,
            searchText: this.keyword,
            page: this.currentPage,
            size: this.pageSize
          }
        )
      }).then(res => {
        if (requestId !== this.loadRequestId) {
          return;
        }
        if (0 === res.data.code) {
          this.currentPage = res.data.pagination.page;
          this.pageSize = res.data.pagination.size;
          this.totalCount = res.data.pagination.total;
          this.tableData = res.data.data;
        } else {
          alert(this.$t('interface.loadFailed') + res.data.message);
        }
      }
      );
    },
    // Both dropdowns are read page by page (utils/pagedFetch.js): the endpoint clamps a page to
    // 1000 rows, so one "everything" request left every group or module beyond that line out
    loadGroupList () {
      this.groupLists = [];
      fetchAllPages(this.$http, {
        url: "/datapoly/manager/api/v1/group/listAll",
        data: { searchText: null }
      }).then(
        res => {
          if (0 === res.data.code) {
            this.groupLists = res.data.data;
          } else {
            alert(this.$t('interface.loadFailed') + res.data.message);
          }
        }
      );
    },
    loadModuleList () {
      this.moduleLists = [];
      fetchAllPages(this.$http, {
        url: "/datapoly/manager/api/v1/module/listAll",
        data: { searchText: null }
      }).then(
        res => {
          if (0 === res.data.code) {
            this.moduleLists = res.data.data;
          } else {
            alert(this.$t('interface.loadFailed') + res.data.message);
          }
        }
      );
    },
    /**
     * The status of the online-doc switch is read only where it can be used and read: the switch
     * is offered on SYSTEM_PARAM U (see the 更多 menu), while /param/value/query answers only R.
     * Without U the switch is not on screen; without R the request can only draw a 403.
     */
    loadApiDocStatusIfAllowed () {
      if (this.$can('SYSTEM_PARAM', 'U') && this.$can('SYSTEM_PARAM', 'R')) {
        this.loadApiDocOpenStatus();
      }
    },
    loadApiDocOpenStatus () {
      this.$http.get(
        "/datapoly/manager/api/v1/param/value/query?key=apiDocOpen"
      ).then(res => {
        if (0 === res.data.code) {
          this.apiDocStatus = res.data.data;
        } else {
          if (res.data.message) {
            alert(this.$t('interface.operationFailed') + res.data.message);
          }
        }
      });
    },
    searchByKeyword: function () {
      this.currentPage = 1;
      this.loadData();
    },
    /**
     * The content hits of the search bar's keyword, next to the list the name/path filter narrows. The
     * request is sequenced like the list's: a slow answer to an earlier keyword must not overwrite a newer one.
     * No keyword: the panel goes away and nothing is asked.
     */
    loadContentHits: function () {
      const keyword = (this.contentKeyword || '').trim()
      if (!keyword) {
        this.contentHits = []
        return Promise.resolve()
      }
      const requestId = ++this.contentHitsRequest
      return this.$http({
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        url: '/datapoly/manager/api/v1/assignment/search-content',
        data: JSON.stringify({ keyword: keyword, engine: this.contentEngine || null })
      }).then(res => {
        if (requestId !== this.contentHitsRequest) {
          return
        }
        this.contentHits = 0 === res.data.code && Array.isArray(res.data.data) ? res.data.data : []
      }).catch(() => {
        if (requestId === this.contentHitsRequest) {
          this.contentHits = []
        }
      })
    },
    clearContentSearch: function () {
      this.contentKeyword = null
      this.contentHits = []
    },
    openContentHit: function (hit) {
      this.$router.push({ path: '/interface/detail', query: { id: hit.apiId } })
    },
    hanldeSwitchApiDoc: function () {
      // v-model has already moved the switch to the new value: the one it had before is what a
      // failed save has to put back, or the control keeps showing the opposite of the truth
      // until the page is reloaded
      const previousStatus = !this.apiDocStatus;
      this.$http.post(
        "/datapoly/manager/api/v1/param/value/update?key=apiDocOpen&value=" + this.apiDocStatus
      ).then(res => {
        if (0 === res.data.code) {
          this.loadApiDocOpenStatus();
        } else {
          this.apiDocStatus = previousStatus;
          if (res.data.message) {
            alert(this.$t('interface.operationFailed') + res.data.message);
          }
        }
      }).catch(() => {
        this.apiDocStatus = previousStatus;
      });
    },
    /**
     * The switch lives in the 更多 menu together with a label; clicking the label toggles it
     * too (a change made by v-model does not fire the switch's own @change).
     */
    handleApiDocToggle: function () {
      this.apiDocStatus = !this.apiDocStatus;
      this.hanldeSwitchApiDoc();
    },
    /**
     * Toolbar 更多 menu — export, import and the online doc entry. Row actions keep their
     * own menu in handleMoreCommand.
     */
    handleToolbarCommand: function (command) {
      if (command === 'export') {
        this.handleBatchExport();
      } else if (command === 'import') {
        this.triggerImport();
      } else if (command === 'onlineDoc') {
        this.openOnlineApiDoc();
      }
    },
    boolFormatOpen (row) {
      if (row.open === true) {
        return this.$t('common.yes');
      } else {
        return this.$t('common.no');
      }
    },
    boolFormatAlarm (row) {
      if (row.alarm === true) {
        return this.$t('interface.on');
      } else {
        return this.$t('interface.off');
      }
    },
    handleSearch: function () {
      this.currentPage = 1;
      this.loadData();
    },
    handleStatusFilterChange: function () {
      this.currentPage = 1;
      this.loadData();
    },
    handleCreate: function () {
      this.$router.push('/interface/create')
    },
    openOnlineApiDoc: function () {
      this.selectedOpenApiDocType = this.openApiDocs[0].key;
      this.selectOpenApiDocsDialogVisible = true;
    },
    handleOpenApiDoc: function () {
      this.$http({
        method: "GET",
        url: "/datapoly/manager/api/v1/node/gateway"
      }).then(
        res => {
          if (0 === res.data.code) {
            if (res.data.data && typeof res.data.data === 'string') {
              var url = res.data.data + '/apidoc/' + this.selectedOpenApiDocType + '/index.html';
              window.open(url, '_blank');
            }
          } else {
            if (res.data.message) {
              alert(this.$t('message.operationFailed') + res.data.message);
            }
          }
          this.selectOpenApiDocsDialogVisible = false;
        }
      );
    },
    handleDetail: function (index, row) {
      this.$router.push({ path: '/interface/detail', query: { id: row.id } })
    },
    handleUpdate: function (index, row) {
      this.$router.push({ path: '/interface/update', query: { id: row.id } })
    },
    handleDelete: function (index, row) {
      this.$confirm(
        this.$t('interface.confirmDelete') + row.id + "?",
        this.$t('common.warning'),
        {
          confirmButtonText: this.$t('common.confirm'),
          cancelButtonText: this.$t('common.cancel'),
          type: "warning"
        }
      ).then(() => {
        this.$http.delete(
          "/datapoly/manager/api/v1/assignment/delete/" + row.id
        ).then(res => {
          if (0 === res.data.code) {
            // The row that was just removed was the last one on this page: that page no longer
            // exists, and loading it again would come back empty
            if (this.currentPage > 1 && this.tableData.length <= 1) {
              this.currentPage--;
            }
            this.loadData();
          } else {
            if (res.data.message) {
              alert(this.$t('interface.deleteFailed') + res.data.message);
            }
          }
        });
      });
    },
    handlePublish: function (index, row) {
      this.selectRowId = row.id
      this.publishDialogVisible = true
    },
    handlePublishVersion: function () {
      if (!this.publishVersionDesc) {
        this.$alert(this.$t('interface.versionDescRequired'), this.$t('common.error'),
          {
            confirmButtonText: this.$t('common.confirm'),
            type: "error"
          }
        );
        return;
      }
      if (this.publishing) {
        return;
      }
      this.publishing = true;
      this.$http({
        method: "PUT",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/publish",
        data: JSON.stringify({
          id: this.selectRowId,
          description: this.publishVersionDesc,
        })
      }).then(res => {
        this.publishing = false;
        if (0 === res.data.code) {
          this.selectRowId = null;
          this.publishVersionDesc = null;
          this.publishDialogVisible = false
          this.$message(this.$t('interface.publishSuccess'));
        } else {
          if (res.data.message) {
            alert(this.$t('interface.publishFailed') + res.data.message);
          }
        }
      }).catch(() => {
        this.publishing = false;
      });
    },
    /**
     * Shared by every version picker on this page — the online dialog, quick online and the history
     * dialog show the same list. Resolves with it, or with null once the failure has been reported.
     */
    loadVersionList: function (bizId) {
      return this.$http({
        method: "GET",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/version/list/" + bizId,
      }).then(res => {
        if (0 !== res.data.code) {
          if (res.data.message) {
            alert(this.$t('interface.getVersionListFailed') + res.data.message);
          }
          return null;
        }
        this.versions = res.data.data || [];
        return this.versions;
      });
    },
    handleOnline: function (index, row) {
      this.selectRowId = row.id;
      // cleared on every open: a commitId left over from another row's cancelled dialog would
      // otherwise pass the "select a version" guard below and be sent along with this row's id
      this.selectCommitId = 0;
      this.loadVersionList(row.id).then(versions => {
        if (versions) {
          this.versionDialogVisible = true;
        }
      });
    },
    handleShowHistoryVersion: function (index, row) {
      this.selectRowId = row.id;
      this.loadVersionList(row.id).then(versions => {
        if (versions) {
          this.historyDialogVisible = true;
        }
      });
    },
    handleViewHistoryVersion: function (index, row) {
      // the detail page renders a version snapshot read-only and its "exit version view" button goes
      // back to the draft, so the content is shown by that one renderer instead of a second copy here
      this.historyDialogVisible = false;
      this.$router.push({ path: '/interface/detail', query: { id: this.selectRowId, commitId: row.commitId } });
    },
    /**
     * Row actions that do not earn a button of their own — the table's 操作 column only
     * shows the primary lifecycle action (快速上线/下线), 编辑 and the 更多 menu; 上线, 发版,
     * 历史版本 and 删除 are its items. The handlers ignore the row index, so 0 is passed
     * like the other callers do.
     */
    handleMoreCommand: function (command, row) {
      if (command === 'online') {
        this.handleOnline(0, row);
      } else if (command === 'publish') {
        this.handlePublish(0, row);
      } else if (command === 'history') {
        this.handleShowHistoryVersion(0, row);
      } else if (command === 'delete') {
        this.handleDelete(0, row);
      }
    },
    formatVersionOnline: function (row) {
      if (row.online === true) {
        return this.$t('common.yes');
      } else {
        return "-";
      }
    },
    handleDeploy: function () {
      if (!this.selectCommitId || this.selectCommitId <= 0) {
        this.$alert(this.$t('interface.selectVersionFirst'), this.$t('common.error'),
          {
            confirmButtonText: this.$t('common.confirm'),
            type: "error"
          }
        );
        return;
      }
      this.$http({
        method: "PUT",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/deploy/" + this.selectRowId + "?commitId=" + this.selectCommitId,
      }).then(res => {
        if (0 === res.data.code) {
          this.selectRowId = null;
          this.selectCommitId = null;
          this.versionDialogVisible = false;
          this.$message(this.$t('interface.onlineSuccess'));
          this.loadData();
        } else {
          if (res.data.message) {
            alert(this.$t('interface.onlineFailed') + res.data.message);
          }
        }
      });
    },
    handleQuickOnline: function (index, row) {
      if (this.publishing) {
        return;
      }
      this.loadVersionList(row.id).then(versions => {
        if (!versions) {
          return;
        }
        // the backend numbers a new commit as max(version)+1, so the announced number is the one it will take
        const nextVersion = versions.length > 0 ? versions[0].version + 1 : 1;
        this.$confirm(
          this.$t('interface.quickOnlineConfirm') + " V" + nextVersion + "?",
          this.$t('common.warning'),
          {
            confirmButtonText: this.$t('common.confirm'),
            cancelButtonText: this.$t('common.cancel'),
            type: "warning"
          }
        ).then(() => {
          this.publishAndDeployLatest(row.id);
        });
      });
    },
    publishAndDeployLatest: function (rowId) {
      if (this.publishing) {
        return;
      }
      this.publishing = true;
      this.$http({
        method: "PUT",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/publish",
        data: JSON.stringify({
          id: rowId,
          description: this.$t('interface.quickOnline'),
        })
      }).then(res => {
        this.publishing = false;
        if (0 !== res.data.code) {
          if (res.data.message) {
            alert(this.$t('interface.publishFailed') + res.data.message);
          }
          return;
        }
        this.loadVersionList(rowId).then(versions => {
          if (!versions) {
            return;
          }
          if (versions.length === 0) {
            // the publish call succeeded but no version came back: say so, never deploy an assumed one
            this.$alert(this.$t('interface.latestVersionMissing'), this.$t('common.error'),
              {
                confirmButtonText: this.$t('common.confirm'),
                type: "error"
              }
            );
            return;
          }
          // ordered by version DESC: the first row is the version just published, i.e. the default target
          const latest = versions[0];
          this.$http({
            method: "PUT",
            headers: {
              'Content-Type': 'application/json'
            },
            url: "/datapoly/manager/api/v1/assignment/deploy/" + rowId + "?commitId=" + latest.commitId,
          }).then(deployRes => {
            if (0 === deployRes.data.code) {
              this.$message(this.$t('interface.quickOnlineSuccess') + " V" + latest.version);
              this.loadData();
            } else {
              if (deployRes.data.message) {
                alert(this.$t('interface.onlineFailed') + deployRes.data.message);
              }
            }
          });
        });
      });
    },
    handleOffline: function (index, row) {
      // Going offline cuts the callers off at once: like publish, quick online and delete, it asks
      // first instead of acting on the click
      this.$confirm(
        this.$t('interface.offlineConfirm') + row.id + "?",
        this.$t('common.warning'),
        {
          confirmButtonText: this.$t('common.confirm'),
          cancelButtonText: this.$t('common.cancel'),
          type: "warning"
        }
      ).then(() => {
        this.$http({
          method: "PUT",
          headers: {
            'Content-Type': 'application/json'
          },
          url: "/datapoly/manager/api/v1/assignment/retire/" + row.id,
        }).then(res => {
          if (0 === res.data.code) {
            this.$message(this.$t('interface.offlineSuccess'));
            this.loadData();
          } else {
            if (res.data.message) {
              alert(this.$t('interface.offlineFailed') + res.data.message);
            }
          }
        });
      });
    },
    handleSelectionChange (arr) {
      // selection-change carries the whole current selection: a row the user unchecked leaves the
      // batch with it, instead of staying in the export until every row was unchecked
      this.idsSelected = arr.map(item => item.id);
      this.isSelected = 0 === this.idsSelected.length;
    },
    handleBatchExport: function () {
      const request = this.$http({
        method: "POST",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/assignment/export",
        data: JSON.stringify(this.idsSelected),
        responseType: 'blob',
      });
      return this.saveExportResponse(request);
    },
    /**
     * A successful export carries the attachment header (ExportImportService) and is saved as
     * the file. Anything else is a failure whose body is the ResultEntity — in a Blob, because
     * responseType is 'blob', which is why the response interceptor could not read its code and
     * why a non-2xx answer arrives here as a rejection. Such a body is unwrapped and reported
     * instead of being saved as if it were the file.
     *
     * One catch: when the UI runs cross-origin (npm run dev talks to the manager on another
     * origin), CORS keeps the attachment header away from JS, so a 2xx body without it is read
     * instead — the file is a JSON array, the error a JSON object carrying a code.
     */
    saveExportResponse: async function (request) {
      try {
        const resp = await request;
        const isFile = !!(resp.headers && resp.headers['content-disposition']);
        const body = isFile ? null : await this.readExportBody(resp.data);
        if (isFile || Array.isArray(body)) {
          const blob = new Blob([resp.data], { type: (resp.headers || {})['content-type'] });
          this.downloadFile(blob, "datapoly_interfaces.json");
          return;
        }
        this.reportExportError(body, null);
      } catch (err) {
        this.reportExportError(await this.readExportBody(err && err.data), err);
      }
    },
    /** The JSON inside an export body (a Blob); null when there is nothing to parse. */
    readExportBody: function (data) {
      if (!data || typeof data.text !== 'function') {
        return Promise.resolve(null);
      }
      return data.text().then(text => {
        try {
          return text ? JSON.parse(text) : null;
        } catch (e) {
          return null;
        }
      }).catch(() => null);
    },
    /**
     * Say why an export produced no file. A dead session gets the interceptor's own treatment
     * (popup gate + login page, see assets/http.js); any other ResultEntity shows the backend
     * message; a request that left no readable body behind falls back to the generic notice.
     */
    reportExportError: function (body, err) {
      if (body && typeof body.code !== 'undefined') {
        if (401 === body.code) {
          redirectToLoginIfAuthError(body, this.$router, message => this.alertExportError(message));
          return;
        }
        this.alertExportError(this.$t('interface.exportFailed') + (body.message || ''));
        return;
      }
      this.alertExportError(this.$t('interface.exportFailed') + ((err && err.message) || ''));
    },
    alertExportError (message) {
      this.$alert(message, this.$t('common.error'),
        {
          confirmButtonText: this.$t('common.confirm'),
          type: "error"
        }
      );
    },
    downloadFile: function (blob, fileName) {
      if ('download' in document.createElement('a')) {
        const link = document.createElement('a');
        link.href = window.URL.createObjectURL(blob); // download URL
        link.download = fileName; // file name on save
        link.style.display = 'none';
        document.body.appendChild(link);
        link.click(); // trigger download
        window.URL.revokeObjectURL(link.href); // release the blob
        document.body.removeChild(link); // remove element after download
      } else {
        // IE10+ download
        window.navigator.msSaveBlob(blob, fileName);
      }
    },
    triggerImport: function () {
      this.$refs.importInput.click();
    },
    handleImportFileChange: function (event) {
      const file = event.target.files && event.target.files[0];
      // reset first: picking the same file twice in a row must fire change again
      event.target.value = '';
      if (file) {
        this.handleFileUpload({ file: file });
      }
    },
    handleFileUpload: function (options) {
      const formData = new FormData();
      formData.append("file", options.file);
      this.$http({
        method: "POST",
        headers: {
          'Content-Type': 'multipart/form-data'
        },
        url: "/datapoly/manager/api/v1/assignment/import",
        data: formData,
      })
        .then(res => {
          if (0 === res.data.code) {
            this.$message.success(this.$t('interface.importSuccess'));
            // the report (round 3, C1): the functions the file created, skipped and lacks — only when there are any
            const report = res.data.data || {}
            const skipped = (report.functionsSkipped || []).length
            const missing = report.functionsMissing || []
            if (report.functionsImported || skipped || missing.length) {
              this.$message({
                message: this.$t('interface.importReportFunctions', { imported: report.functionsImported || 0, skipped: skipped, missing: missing.length })
                  + (missing.length ? ' — ' + this.$t('interface.importMissingFunctions', { names: missing.join(', ') }) : ''),
                type: 'warning',
                duration: 8000,
                showClose: true
              })
            }
            this.loadData();
          } else {
            if (res.data.message) {
              this.$alert(this.$t('interface.importFailed') + res.data.message, this.$t('common.error'),
                {
                  confirmButtonText: this.$t('common.confirm'),
                  type: "error"
                }
              );
            }
          }
        })
        .catch(err => {
          this.$message.error(this.$t('interface.importFailed') + ((err && err.message) || ''));
        });
    },
    handleSizeChange: function (pageSize) {
      this.pageSize = pageSize;
      this.currentPage = 1;
      this.loadData();
    },

    handleCurrentChange: function (currentPage) {
      this.currentPage = currentPage;
      this.loadData();
    }
  },
  created () {
    this.loadGroupList();
    this.loadModuleList();
    // The switch's status is read only for users who are offered it and may read it (see
    // loadApiDocStatusIfAllowed); for everybody else the request just drew a 403 on every visit.
    // The matrix is still on its way on a hard refresh or a direct visit — can() is not a
    // verdict until it is in — so those get their answer from the watcher on permissionSettled.
    // Already in hand (navigation inside the SPA) or ADMIN: decided right now, and the watcher
    // has nothing left to add.
    if (this.permissionSettled) {
      this.loadApiDocStatusIfAllowed();
    }
    this.loadData();
  },
};
</script>

<style scoped>
.el-card,
.el-message {
  width: 100%;
  height: 100%;
  overflow: auto;
}

.el-table ::v-deep .el-table__body-wrapper {
  overflow-x: auto;
}

.el-table ::v-deep .el-table__body {
  min-width: 1500px;
}

.demo-table-expand {
  font-size: 0;
}

.demo-table-expand label {
  width: 90px;
  color: var(--dp-text-secondary);
}

.demo-table-expand .el-form-item {
  margin-right: 0;
  margin-bottom: 0;
  width: 50%;
}


/* The content hits panel above the list: one compact row per hit, clickable as a whole */
.content-hits {
  margin: 0 0 10px;
  border-color: var(--dp-border, #3c3f41);
}

.content-hits-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: var(--dp-text-secondary);
}

.content-hit-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 4px 6px;
  font-size: 12px;
  line-height: 20px;
  cursor: pointer;
  border-radius: 3px;
}

.content-hit-row:hover {
  background: var(--dp-bg-inset);
}

.content-hit-name {
  color: var(--dp-text-primary);
  font-weight: 500;
}

.content-hit-path,
.content-hit-line {
  color: var(--dp-text-secondary);
  white-space: nowrap;
}

.content-hit-snippet {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: var(--dp-font-code, monospace);
  color: var(--dp-text-primary);
}

.el-input.is-disabled .el-input__inner {
  background-color: var(--dp-bg-inset);
  border-color: var(--dp-border);
  color: var(--dp-text-placeholder);
  cursor: pointer;
}

.assignment-list-top {
  width: 100%;
  display: flex;
  align-items: center;
  padding: 5px;
}

.left-search-input {
  flex: 1;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.right-button-group {
  display: flex;
  align-items: center;
  flex-shrink: 0;
  margin-left: 10px;
  gap: 5px;
}

/* The doc switch row in the 更多 menu: Element's item is a 36px line box, so lay the
   label and the switch out as a flex row instead of inline text. */
.doc-switch-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.doc-switch-label {
  margin-right: 16px;
}

.doc-switch-state {
  margin-right: 8px;
  color: #909399;
}
</style>
