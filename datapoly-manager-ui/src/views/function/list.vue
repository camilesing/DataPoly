<template>
  <div>
    <el-card>
      <div class="fn-list-top">
        <div class="left-search-input-group">
          <div class="left-search-input">
            <el-input :placeholder="$t('fn.searchPlaceholder')"
                      size="mini"
                      v-model="keyword"
                      @change="searchByKeyword"
                      :clearable=true
                      style="width:300px">
            </el-input>
          </div>
        </div>
        <div class="right-add-button-group">
          <!-- C/U/D through the matrix alone (permissions.js is the one judge); R is the USER default -->
          <el-button v-if="$can('SCRIPT_FUNCTION','C')"
                     type="primary"
                     size="mini"
                     icon="el-icon-document-add"
                     @click="handleAdd">{{ $t('fn.add') }}</el-button>
        </div>
      </div>

      <el-table :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                :data="tableData"
                size="small"
                border>
        <el-table-column prop="id"
                         :label="$t('fn.id')"
                         min-width="5%"></el-table-column>
        <el-table-column prop="name"
                         :label="$t('fn.name')"
                         show-overflow-tooltip
                         min-width="18%">
          <template slot-scope="scope">
            <el-link class="btn-text"
                     type="primary"
                     @click="handleDetail(scope.$index, scope.row)">{{ scope.row.name }}</el-link>
          </template>
        </el-table-column>
        <el-table-column prop="description"
                         :label="$t('fn.description')"
                         show-overflow-tooltip
                         min-width="22%"></el-table-column>
        <el-table-column prop="returnType"
                         :label="$t('fn.returnType')"
                         show-overflow-tooltip
                         min-width="10%"></el-table-column>
        <el-table-column :label="$t('fn.parameters')"
                         min-width="8%">
          <template slot-scope="scope">
            {{ $t('fn.paramCount', { n: (scope.row.parameters || []).length }) }}
          </template>
        </el-table-column>
        <el-table-column prop="enabled"
                         :label="$t('fn.enabled')"
                         :formatter="boolFormatEnabled"
                         min-width="7%"></el-table-column>
        <el-table-column prop="updateTime"
                         :label="$t('fn.updateTime')"
                         min-width="14%"></el-table-column>
        <el-table-column :label="$t('common.operation')"
                         :width="operationColumnWidth">
          <template slot-scope="scope">
            <el-button-group>
              <el-button v-if="$can('SCRIPT_FUNCTION','R')"
                         size="small"
                         type="success"
                         icon="el-icon-document"
                         @click="handleDetail(scope.$index, scope.row)"
                         round>{{ $t('fn.detail') }}</el-button>
              <el-button v-if="$can('SCRIPT_FUNCTION','U')"
                         size="small"
                         type="warning"
                         icon="el-icon-edit"
                         @click="handleUpdate(scope.$index, scope.row)"
                         round>{{ $t('fn.edit') }}</el-button>
              <el-button v-if="$can('SCRIPT_FUNCTION','D')"
                         size="small"
                         type="danger"
                         icon="el-icon-delete"
                         @click="handleDelete(scope.$index, scope.row)"
                         round>{{ $t('common.delete') }}</el-button>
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
  </div>
</template>

<script>
// The shared script functions' list (D4): search, page, open; create/update/delete behind their matrix cells.
// Deleting asks first and names the number of APIs whose script calls the function, so a caller is never
// left with a fn.name that stopped existing.
export default {
  name: 'ScriptFunctionList',
  data () {
    return {
      keyword: null,
      tableData: [],
      currentPage: 1,
      pageSize: 10,
      totalCount: 0,
      operationColumnWidth: 260
    }
  },
  mounted () {
    this.loadData()
  },
  methods: {
    boolFormatEnabled (row) {
      return row.enabled ? this.$t('common.yes') : this.$t('common.no')
    },
    searchByKeyword () {
      this.currentPage = 1
      this.loadData()
    },
    handleSizeChange (pageSize) {
      this.pageSize = pageSize
      this.loadData()
    },
    handleCurrentChange (currentPage) {
      this.currentPage = currentPage
      this.loadData()
    },
    loadData () {
      const requestId = (this.loadRequestId || 0) + 1
      this.loadRequestId = requestId
      this.$http({
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        url: '/datapoly/manager/api/v1/script-function/list',
        data: window.JSON.stringify({
          searchText: this.keyword,
          page: this.currentPage,
          size: this.pageSize
        })
      }).then(res => {
        if (requestId !== this.loadRequestId) {
          return
        }
        if (0 === res.data.code) {
          // a paged answer carries its page; anything else (a stale stub) leaves the page as it is
          if (res.data.pagination) {
            this.currentPage = res.data.pagination.page
            this.pageSize = res.data.pagination.size
            this.totalCount = res.data.pagination.total
          }
          this.tableData = res.data.data || []
        } else {
          this.$alert(res.data.message, this.$t('fn.loadFailed'))
        }
      })
    },
    handleAdd () {
      this.$router.push({ path: '/interface/function/detail' })
    },
    handleDetail (index, row) {
      this.$router.push({ path: '/interface/function/detail', query: { id: row.id, readonly: '1' } })
    },
    handleUpdate (index, row) {
      this.$router.push({ path: '/interface/function/detail', query: { id: row.id } })
    },
    /** The number of callers comes from the server before the question is asked. */
    handleDelete (index, row) {
      this.$http({
        method: 'GET',
        url: '/datapoly/manager/api/v1/script-function/' + row.id + '/usages'
      }).then(res => {
        const callers = 0 === res.data.code && Array.isArray(res.data.data) ? res.data.data.length : 0
        const text = callers
          ? this.$t('fn.deleteConfirm', { name: row.name, n: callers })
          : this.$t('fn.deleteConfirmNone', { name: row.name })
        this.confirmDelete(row, text)
      }).catch(() => {
        this.confirmDelete(row, this.$t('fn.deleteConfirmNone', { name: row.name }))
      })
    },
    confirmDelete (row, text) {
      this.$confirm(text, this.$t('fn.deleteConfirmTitle'), {
        confirmButtonText: this.$t('common.confirm'),
        cancelButtonText: this.$t('common.cancel'),
        type: 'warning'
      }).then(() => {
        this.$http({
          method: 'DELETE',
          url: '/datapoly/manager/api/v1/script-function/delete/' + row.id
        }).then(res => {
          if (0 === res.data.code) {
            this.$message(this.$t('message.deleteSuccess'))
            this.loadData()
          } else {
            this.$alert(res.data.message, this.$t('fn.usagesLoadFailed'))
          }
        })
      }).catch(() => {
        // cancelled
      })
    }
  }
}
</script>

<style scoped>
.fn-list-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.left-search-input-group {
  display: flex;
  align-items: center;
}

.btn-text {
  font-size: 13px;
}
</style>
