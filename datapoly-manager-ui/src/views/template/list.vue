<template>
  <div>
    <el-card>
      <div class="fn-list-top">
        <div class="left-search-input-group">
          <div class="left-search-input">
            <el-input :placeholder="$t('tpl.searchPlaceholder')"
                      size="mini"
                      v-model="keyword"
                      @change="searchByKeyword"
                      :clearable=true
                      style="width:260px">
            </el-input>
            <el-select size="mini"
                       v-model="engine"
                       @change="searchByKeyword"
                       :placeholder="$t('tpl.engine')"
                       clearable
                       style="width:140px;margin-left:8px">
              <el-option v-for="e in engines" :key="e" :label="e" :value="e"></el-option>
            </el-select>
          </div>
        </div>
        <div class="right-add-button-group">
          <!-- C/U/D through the matrix alone (permissions.js is the one judge); R is the USER default -->
          <el-button v-if="$can('SCRIPT_FUNCTION','C')"
                     type="primary"
                     size="mini"
                     icon="el-icon-document-add"
                     @click="handleAdd">{{ $t('tpl.add') }}</el-button>
        </div>
      </div>

      <el-table :header-cell-style="{background:'var(--dp-bg-inset)',color:'var(--dp-text-secondary)'}"
                :data="tableData"
                size="small"
                border>
        <el-table-column prop="id"
                         :label="$t('tpl.id')"
                         min-width="5%"></el-table-column>
        <el-table-column prop="name"
                         :label="$t('tpl.name')"
                         show-overflow-tooltip
                         min-width="20%">
          <template slot-scope="scope">
            <el-link class="btn-text"
                     type="primary"
                     @click="handleDetail(scope.$index, scope.row)">{{ scope.row.name }}</el-link>
          </template>
        </el-table-column>
        <el-table-column prop="description"
                         :label="$t('tpl.description')"
                         show-overflow-tooltip
                         min-width="30%"></el-table-column>
        <el-table-column prop="engine"
                         :label="$t('tpl.engine')"
                         min-width="8%"></el-table-column>
        <el-table-column :label="$t('tpl.builtin')"
                         min-width="8%">
          <template slot-scope="scope">
            {{ scope.row.builtin ? $t('common.yes') : $t('common.no') }}
          </template>
        </el-table-column>
        <el-table-column prop="enabled"
                         :label="$t('tpl.enabled')"
                         :formatter="boolFormatEnabled"
                         min-width="7%"></el-table-column>
        <el-table-column prop="updateTime"
                         :label="$t('tpl.updateTime')"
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
                         round>{{ $t('tpl.detail') }}</el-button>
              <!-- a builtin is read-only: the way to make it yours is a copy -->
              <el-button v-if="$can('SCRIPT_FUNCTION','U') && !scope.row.builtin"
                         size="small"
                         type="warning"
                         icon="el-icon-edit"
                         @click="handleUpdate(scope.$index, scope.row)"
                         round>{{ $t('tpl.edit') }}</el-button>
              <el-button v-if="$can('SCRIPT_FUNCTION','C') && scope.row.builtin"
                         size="small"
                         type="warning"
                         icon="el-icon-copy-document"
                         @click="handleUpdate(scope.$index, scope.row, true)"
                         round>{{ $t('tpl.copy') }}</el-button>
              <el-button v-if="$can('SCRIPT_FUNCTION','D') && !scope.row.builtin"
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
// The script templates' list (round 3, D2): search, filter by engine, page, open; create/update/delete behind
// their matrix cells; a builtin is opened read-only and copied, never edited or deleted.
export default {
  name: 'ScriptTemplateList',
  data () {
    return {
      keyword: null,
      engine: null,
      engines: ['SQL', 'SCRIPT', 'GRAPHQL'],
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
        url: '/datapoly/manager/api/v1/script-template/list' + (this.engine ? '?engine=' + this.engine : ''),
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
          if (res.data.pagination) {
            this.currentPage = res.data.pagination.page
            this.pageSize = res.data.pagination.size
            this.totalCount = res.data.pagination.total
          }
          this.tableData = res.data.data || []
        } else {
          this.$alert(res.data.message, this.$t('tpl.loadFailed'))
        }
      })
    },
    handleAdd () {
      this.$router.push({ path: '/interface/template/detail' })
    },
    handleDetail (index, row) {
      this.$router.push({ path: '/interface/template/detail', query: { id: row.id, readonly: '1' } })
    },
    handleUpdate (index, row, asCopy) {
      this.$router.push({ path: '/interface/template/detail', query: asCopy ? { id: row.id, copy: '1' } : { id: row.id } })
    },
    handleDelete (index, row) {
      this.$confirm(this.$t('tpl.deleteConfirm', { name: row.name }), this.$t('tpl.deleteConfirmTitle'), {
        confirmButtonText: this.$t('common.confirm'),
        cancelButtonText: this.$t('common.cancel'),
        type: 'warning'
      }).then(() => {
        this.$http({
          method: 'DELETE',
          url: '/datapoly/manager/api/v1/script-template/delete/' + row.id
        }).then(res => {
          if (0 === res.data.code) {
            this.$message(this.$t('message.deleteSuccess'))
            this.loadData()
          } else {
            this.$alert(res.data.message, this.$t('common.error'))
          }
        })
      }).catch(() => {
        // stayed
      })
    }
  }
}
</script>

<style scoped>
.fn-list-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}
</style>
