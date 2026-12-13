<template>
  <div>
    <el-card>
      <div class="group-list-top">
        <div class="left-search-input-group">
          <div class="left-search-input">
            <el-input :placeholder="$t('module.searchPlaceholder')"
                      size="mini"
                      v-model="searchText"
                      :clearable=true
                      style="width:300px"
                      @change="searchByKeyword">
            </el-input>
          </div>
        </div>
        <div class="right-add-button-group">
          <el-button v-if="$can('MCP_CLIENT','C')" type="primary"
                     size="mini"
                     icon="el-icon-document-add"
                     @click="addGroup">{{ $t('mcp.add') }}</el-button>
        </div>
      </div>

      <el-table :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                :data="tableData"
                size="small"
                border>
        <el-table-column prop="id"
                         :label="$t('mcp.id')"
                         min-width="5%"></el-table-column>
        <el-table-column prop="name"
                         :label="$t('mcp.name')"
                         show-overflow-tooltip
                         min-width="18%"></el-table-column>
        <!-- A manage token is admin-equivalent (it reaches the admin MCP server): it has to be
             recognisable in the list at a glance -->
        <el-table-column :label="$t('mcp.tokenType')"
                         min-width="10%">
          <template slot-scope="scope">
            <el-tag v-if="scope.row.manage"
                    type="danger"
                    effect="dark"
                    size="mini">{{ $t('mcp.manageToken') }}</el-tag>
            <el-tag v-else
                    type="info"
                    size="mini">{{ $t('mcp.dataToken') }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createTime"
                         :label="$t('mcp.createTime')"
                         min-width="18%"></el-table-column>
        <el-table-column prop="updateTime"
                         :label="$t('mcp.updateTime')"
                         show-overflow-tooltip
                         min-width="20%"></el-table-column>
        <el-table-column :label="$t('mcp.operation')"
                         :width="operationColumnWidth">
          <template slot-scope="scope">
            <el-button-group>
              <el-button v-if="$isAdmin()" size="small"
                         type="success"
                         icon="el-icon-document"
                         @click="handleShowToken(scope.$index, scope.row)"
                         round>{{ $t('mcp.view') }}</el-button>
              <el-button v-if="$can('MCP_CLIENT','U')" size="small"
                         type="warning"
                         icon="el-icon-edit"
                         @click="handleUpdate(scope.$index, scope.row)"
                         round>{{ $t('mcp.edit') }}</el-button>
              <el-button v-if="$can('MCP_CLIENT','D')" size="small"
                         type="danger"
                         icon="el-icon-delete"
                         @click="handleDelete(scope.$index, scope.row)"
                         round>{{ $t('mcp.delete') }}</el-button>
            </el-button-group>
          </template>
        </el-table-column>
      </el-table>
      <div class="page"
           align="right">
        <el-pagination @size-change="handleSizeChange"
                       @current-change="handleCurrentChange"
                       :current-page="currentPageNum"
                       :page-sizes="[5, 10, 20, 40]"
                       :page-size="currentPageSize"
                       layout="total, sizes, prev, pager, next, jumper"
                       :total="totalItemCount"></el-pagination>
      </div>

      <el-dialog :title="$t('mcp.view')"
                 :visible.sync="ShowTokenDialog"
                 @close="clearToken">
        <!-- The addresses below are the admin ones for a manage token, the data ones otherwise -->
        <el-alert v-if="tokenIsManage"
                  :title="$t('mcp.manageTokenAddressTip')"
                  type="warning"
                  :closable="false"
                  show-icon
                  style="margin-bottom:10px;"></el-alert>
        <el-form size="mini">
          <el-form-item :label="$t('mcp.mcpToken')"
                        label-width="100px"
                        style="width:100%">
            <el-input type="input"
                      style="width:60%"
                      :spellcheck="false"
                      id="tokenTextInput"
                      v-model="clientTokenValue"></el-input>
            <el-button @click="handleCopyTokenText">{{ $t('mcp.clickToCopy') }}</el-button>
          </el-form-item>
          <el-form-item :label="$t('mcp.sseAddress')"
                        label-width="100px"
                        style="width:100%">
            <el-tooltip effect="dark"
                        :content="$t('mcp.sseTip')"
                        placement="bottom">
              <i class='el-icon-question' />
            </el-tooltip>
            <el-input type="input"
                      style="width:80%"
                      :spellcheck="false"
                      id="sseAddressTextInput"
                      v-model="serverSseUrlAddress"></el-input>
            <el-button style="width:10%"
                       @click="handleCopySseAddressText">{{ $t('mcp.clickToCopy') }}</el-button>
          </el-form-item>
          <el-form-item :label="$t('mcp.streamAddress')"
                        label-width="100px"
                        style="width:100%">
            <el-tooltip effect="dark"
                        :content="$t('mcp.streamTip')"
                        placement="bottom">
              <i class='el-icon-question' />
            </el-tooltip>
            <el-input type="input"
                      style="width:80%"
                      :spellcheck="false"
                      id="streamAddressTextInput"
                      v-model="serverStreamUrlAddress"></el-input>
            <el-button style="width:10%"
                       @click="handleCopyStreamAddressText">{{ $t('mcp.clickToCopy') }}</el-button>
          </el-form-item>
        </el-form>
        <span slot="footer">
          <el-button @click="ShowTokenDialog = false">{{ $t('common.cancel') }}</el-button>
        </span>
      </el-dialog>

      <el-dialog :title="$t('setting.addInfo')"
                 :visible.sync="createFormVisible"
                 :showClose="false"
                 :before-close="handleClose">
        <el-form :model="createform"
                 size="mini"
                 status-icon
                 :rules="rules"
                 ref="createform">
          <el-form-item :label="$t('mcp.name')"
                        label-width="120px"
                        :required=true
                        prop="name"
                        style="width:85%">
            <el-input v-model="createform.name"
                      auto-complete="off"></el-input>
          </el-form-item>
          <!-- Granting a manage token is an ADMIN-only act on the backend (a USER flipping the
               switch would only get a 403), so only an ADMIN is offered it -->
          <el-form-item v-if="$isAdmin()"
                        :label="$t('mcp.manageToken')"
                        label-width="120px">
            <el-switch v-model="createform.manage"
                       :active-value="true"
                       :inactive-value="false"></el-switch>
          </el-form-item>
          <el-form-item v-if="$isAdmin()"
                        label-width="120px">
            <el-alert :title="$t('mcp.manageTokenTip')"
                      type="warning"
                      :closable="false"
                      show-icon></el-alert>
          </el-form-item>
        </el-form>
        <div slot="footer"
             class="dialog-footer">
          <el-button @click="createFormVisible = false">{{ $t('common.cancel') }}</el-button>
          <el-button type="primary"
                     @click="handleCreate">{{ $t('common.confirm') }}</el-button>
        </div>
      </el-dialog>

      <el-dialog :title="$t('setting.updateInfo')"
                 :visible.sync="updateFormVisible"
                 :showClose="false"
                 :before-close="handleClose">
        <el-form :model="updateform"
                 size="mini"
                 status-icon
                 :rules="rules"
                 ref="updateform">
          <el-form-item :label="$t('mcp.name')"
                        label-width="120px"
                        :required=true
                        prop="name"
                        style="width:85%">
            <el-input v-model="updateform.name"
                      auto-complete="off"></el-input>
          </el-form-item>
          <!-- Sent only once it was changed: a request that names no manage flag leaves the
               token's type as it is (the same for a USER, who is not offered the switch) -->
          <el-form-item v-if="$isAdmin()"
                        :label="$t('mcp.manageToken')"
                        label-width="120px">
            <el-switch v-model="updateform.manage"
                       :active-value="true"
                       :inactive-value="false"></el-switch>
          </el-form-item>
          <el-form-item v-if="$isAdmin()"
                        label-width="120px">
            <el-alert :title="$t('mcp.manageTokenTip')"
                      type="warning"
                      :closable="false"
                      show-icon></el-alert>
          </el-form-item>
        </el-form>
        <div slot="footer"
             class="dialog-footer">
          <el-button @click="updateFormVisible = false">{{ $t('common.cancel') }}</el-button>
          <el-button type="primary"
                     @click="handleSave">{{ $t('common.confirm') }}</el-button>
        </div>
      </el-dialog>
    </el-card>
  </div>
</template>

<script>
import qs from "qs";
import operationColumn from '@/utils/operationColumn'

export default {
  mixins: [operationColumn],
  name: "group",
  components: {
  },
  data () {
    return {
      loading: true,
      lists: [],
      tableData: [
      ],
      currentPageNum: 1,
      currentPageSize: 10,
      totalItemCount: 0,
      loadRequestId: 0,
      tokenRequestId: 0,
      searchText: '',
      ShowTokenDialog: false,
      clientTokenValue: '',
      serverSseUrlAddress: '',
      serverStreamUrlAddress: '',
      // whether the token in the box is a manage token (it is shown the admin endpoints)
      tokenIsManage: false,
      createform: {
        name: "",
        manage: false,
      },
      updateform: {
        id: 0,
        name: "",
        manage: false,
      },
      // the value the edit box's manage switch showed when it opened (see handleSave)
      updateManageInitial: false,
      rules: {
        name: [
          {
            required: true,
            message: this.$t('mcp.nameRequired'),
            trigger: "blur"
          }
        ]
      },
      createFormVisible: false,
      updateFormVisible: false
    }
  },
  methods: {
    loadData: function () {
      const requestId = ++this.loadRequestId;
      this.$http({
        method: "POST",
        headers: {
          'Content-Type': 'application/json'
        },
        url: "/datapoly/manager/api/v1/mcp/client/listAll",
        data: JSON.stringify({
          page: this.currentPageNum,
          size: this.currentPageSize,
          searchText: this.searchText
        })
      }).then(res => {
        if (requestId !== this.loadRequestId) {
          return;
        }
        if (0 === res.data.code) {
          this.totalItemCount = res.data.pagination.total
          this.tableData = res.data.data;
        } else {
          alert(this.$t('mcp.loadFailed') + res.data.message);
        }
      }
      ).catch(() => {
        if (requestId === this.loadRequestId) {
          alert(this.$t('mcp.loadFailed'));
        }
      });
    },
    loadManagerAddress: function (token, manage) {
      // belongs to the token read that raised it: once the box is closed, or another token is
      // being looked at, the addresses that arrive later (they carry the token) stay out
      const requestId = this.tokenRequestId;
      this.$http({
        method: "GET",
        url: "/datapoly/manager/api/v1/mcp/client/endpoint"
      }).then(
        res => {
          if (requestId !== this.tokenRequestId) {
            return;
          }
          this.serverSseUrlAddress = '';
          this.serverStreamUrlAddress = '';
          if (0 === res.data.code) {
            // A manage token reaches the admin MCP server, so it gets the admin endpoints; a data
            // token the data ones
            const endpoints = res.data.data || {};
            const admin = manage === true && !!endpoints.adminSseAddrPrefix && !!endpoints.adminStreamAddrPrefix;
            this.serverSseUrlAddress = (admin ? endpoints.adminSseAddrPrefix : endpoints.sseAddrPrefix || '') + token;
            this.serverStreamUrlAddress = (admin ? endpoints.adminStreamAddrPrefix : endpoints.streamAddrPrefix || '') + token;
          } else {
            if (res.data.message) {
              alert(this.$t('mcp.loadFailed') + res.data.message);
            }
          }
        }
      );
    },
    handleClose (done) {
    },
    // The token must not outlive the box: closed, it stayed in the component's state — and so
    // did the two addresses, which carry it
    clearToken: function () {
      this.clientTokenValue = '';
      this.serverSseUrlAddress = '';
      this.serverStreamUrlAddress = '';
      this.tokenIsManage = false;
      // closing the box also retires the reads still on their way (the token, and the two
      // addresses that carry it): a late answer must neither write them back nor reopen the box
      this.tokenRequestId++;
    },
    handleDelete: function (index, row) {
      this.$confirm(
        this.$t('mcp.confirmDeleteClient') + row.id + this.$t('common2.toVersion'),
        this.$t('common.warning'),
        {
          confirmButtonText: this.$t('common.confirm'),
          cancelButtonText: this.$t('common.cancel'),
          type: "warning"
        }
      ).then(() => {
        this.$http.delete(
          "/datapoly/manager/api/v1/mcp/client/delete/" + row.id
        ).then(res => {
          if (0 === res.data.code) {
            // The row that was just removed was the last one on this page: that page no longer
            // exists, and loading it again would come back empty
            if (this.currentPageNum > 1 && this.tableData.length <= 1) {
              this.currentPageNum--;
            }
            this.loadData();
          } else {
            alert(this.$t('mcp.deleteFailed') + res.data.message);
          }
        });
      });
    },
    addGroup: function () {
      this.createFormVisible = true;
      this.createform = { manage: false };
    },
    handleCreate: function () {
      this.$refs['createform'].validate(valid => {
        if (valid) {
          const params = { name: this.createform.name };
          // Only an ADMIN is offered the manage switch, and the backend grants a manage token to
          // an ADMIN only (403 otherwise): a USER's request carries no manage flag at all
          if (this.$isAdmin()) {
            params.manage = this.createform.manage === true;
          }
          this.$http({
            method: "POST",
            headers: {
              'Content-Type': 'application/x-www-form-urlencoded'
            },
            url: "/datapoly/manager/api/v1/mcp/client/create",
            data: qs.stringify(params)
          }).then(res => {
            if (0 === res.data.code) {
              this.createFormVisible = false;
              this.$message(this.$t('mcp.addSuccess'));
              this.createform = { manage: false };
              this.loadData();
            } else {
              alert(this.$t('mcp.addFailedClient') + res.data.message);
            }
          });
        } else {
          alert(this.$t('common.checkInput'));
        }
      });
    },
    handleShowToken: function (index, row) {
      const requestId = ++this.tokenRequestId;
      this.$http({
        method: "GET",
        url: "/datapoly/manager/api/v1/mcp/client/token/" + row.id
      }).then(res => {
        // closed in the meantime, or another token asked for: this read is out of date
        if (requestId !== this.tokenRequestId) {
          return;
        }
        if (0 === res.data.code) {
          this.tokenIsManage = row.manage === true;
          this.loadManagerAddress(res.data.data, this.tokenIsManage);
          this.clientTokenValue = res.data.data;
          this.ShowTokenDialog = true;
        } else {
          alert(this.$t('mcp.loadFailed') + res.data.message);
        }
      }).catch(() => {
        if (requestId === this.tokenRequestId) {
          alert(this.$t('mcp.loadFailed'));
        }
      });
    },
    handleCopyTokenText: function () {
      document.getElementById("tokenTextInput").select()
      document.execCommand("copy")
      this.$message.success(this.$t('mcp.tokenCopied'))
    },
    handleCopySseAddressText: function () {
      document.getElementById("sseAddressTextInput").select()
      document.execCommand("copy")
      this.$message.success(this.$t('mcp.sseCopied'))
    },
    handleCopyStreamAddressText: function () {
      document.getElementById("streamAddressTextInput").select()
      document.execCommand("copy")
      this.$message.success(this.$t('mcp.streamCopied'))
    },
    handleUpdate: function (index, row) {
      this.updateform = JSON.parse(JSON.stringify(row));
      this.updateManageInitial = this.updateform.manage === true;
      this.updateFormVisible = true;
    },
    handleSave: function () {
      this.$refs['updateform'].validate(valid => {
        if (valid) {
          const params = { name: this.updateform.name };
          // The manage flag is sent only when the switch (offered to an ADMIN only) actually
          // changed it: a request that names none leaves the token's type as it is — which is
          // also what a USER's edit does, who never sees the switch
          const manage = this.updateform.manage === true;
          if (this.$isAdmin() && manage !== this.updateManageInitial) {
            params.manage = manage;
          }
          this.$http({
            method: "POST",
            headers: {
              'Content-Type': 'application/x-www-form-urlencoded'
            },
            url: "/datapoly/manager/api/v1/mcp/client/update/" + this.updateform.id,
            data: qs.stringify(params)
          }).then(res => {
            if (0 === res.data.code) {
              this.updateFormVisible = false;
              this.$message(this.$t('mcp.updateSuccess'));
              this.loadData();
              this.updateform = {};
            } else {
              alert(this.$t('message.operationFailed') + res.data.message);
            }
          });
        } else {
          alert(this.$t('common.checkInput'));
        }
      });
    },
    handleSizeChange: function (pageSize) {
      this.currentPageSize = pageSize;
      this.currentPageNum = 1;
      this.loadData();
    },
    handleCurrentChange: function (currentPage) {
      this.currentPageNum = currentPage;
      this.loadData();
    },
    searchByKeyword: function () {
      this.currentPageNum = 1;
      this.loadData();
    },
  },
  mounted () {
    this.loadData();
  }
};
</script>

<style scoped>
.el-table {
  width: 100%;
  height: 100%;
}
.el-card,
.el-message {
  width: 100%;
  height: 100%;
  overflow: auto;
}
.group-list-top {
  width: 100%;
  display: flex;
  justify-content: space-between;
}

.left-search-input-group {
  width: calc(100% - 100px);
  margin-right: auto;
  display: flex;
  justify-content: space-between;
}
.left-search-input {
  width: 300px;
  margin-right: auto;
  margin: 10px 5px;
}
.right-add-button-group {
  width: 100px;
  margin-right: 5px;
  margin: 10px 5px;
}
</style>
