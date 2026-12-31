// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

// 前端权限判据只有这一份：can(module, action) 与 isAdmin() 供菜单显隐（asideBar 的
// ROUTE_MODULES）、按钮显隐（各页面 v-if="$can(...)"）与用户管理入口（ADMIN）使用。
// 数据来自登录响应的 role 与 /user/permission/self 的有效矩阵（ADMIN=全部动作；
// 某模块无配置行=默认只读 R）。矩阵未加载完成时按「默认只读」保守处理——后端仍是
// 权威，这里只决定用户看得见什么，挡不住直连 API（那由 @RequirePermission 负责）。
import Vue from 'vue'
import http from '../assets/axios.js'
import { getAuth } from './authStorage'

const state = Vue.observable({
  ready: false,
  matrix: {}
})

// 登录响应里的角色（ADMIN 的矩阵恒为全通过，无需请求）
function roleFromLogin () {
  return getAuth('role') === 'ADMIN'
}

export function isAdmin () {
  return roleFromLogin()
}

export function can (module, action) {
  if (isAdmin()) {
    return true
  }
  if (!state.ready) {
    // 拉取完成前只放行读——与后端「未配置默认只读」同一保守取向
    return action === 'R'
  }
  const actions = state.matrix[module]
  return !!actions && actions.indexOf(action) !== -1
}

/**
 * can()/isAdmin() 的结论是否已经算数。ADMIN 不依赖矩阵，一上来就算数；其余用户要等矩阵拉取完成
 * ——在那之前 can() 只是「默认只读」的呈现（'R' 恒真、其余恒假），拿它当判定会让没有权限的用户
 * 吃到 403。结论读的是上面的响应式 state：页面用 computed 包一层再 watch 它，就能在它算数的那一刻
 * 补做一次 created 时做不了的判定（created 里它已算数时直接判，之后不会再触发，不重复请求）。
 */
export function isPermissionSettled () {
  return isAdmin() || state.ready
}

/**
 * 登录成功后与应用启动（已带 token 的刷新）时各调用一次：拉取当前登录者的有效
 * 矩阵。矩阵是响应式的（Vue.observable），can() 的调用方在拉取完成后自动重渲染；
 * 失败（含 401 被拦截器接管）时保持未加载状态，页面按只读呈现。
 *
 * 每次拉取都先丢掉手里的矩阵：矩阵是模块级状态，同标签页换账号登录时，上一位用户的
 * 矩阵不能沿用到新矩阵到达之前，更不能在这次拉取失败后继续生效。
 */
export function refreshPermissions (client) {
  const caller = client || http
  resetPermissions()
  return caller.get('/datapoly/manager/api/v1/user/permission/self').then(res => {
    const body = res && res.data
    if (body && 0 === body.code && Array.isArray(body.data)) {
      const matrix = {}
      body.data.forEach(entry => {
        if (entry && entry.module) {
          matrix[entry.module] = entry.actions || []
        }
      })
      state.matrix = matrix
      state.ready = true
    }
    return matrixSnapshot()
  }).catch(() => matrixSnapshot())
}

export function matrixSnapshot () {
  return { ready: state.ready, matrix: state.matrix, admin: isAdmin() }
}

/**
 * 丢掉当前矩阵，回到「未加载 = 默认只读」。登出时调用（本地登录态已清，按钮显隐不能再
 * 按上一位用户的矩阵算），也是 refreshPermissions 的第一步。
 */
export function resetPermissions () {
  state.ready = false
  state.matrix = {}
}

// 测试专用：重置内部状态
export function __resetForTest () {
  resetPermissions()
}

// 测试专用：直接注入一份有效矩阵（绕过 HTTP）
export function __installForTest (matrix, ready) {
  state.matrix = matrix || {}
  state.ready = ready !== false
}
