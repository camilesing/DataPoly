// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

// 登录闸门与登录后的回跳：判据只有这一份（router/index.js 装配、assets/http.js 的 401 跳转、
// 登录页的回跳都用它）。「有没有登录态」只问 utils/authStorage.js，不在这里另读 localStorage。
import { hasAuthToken } from './authStorage'

// Where a visitor ends up after signing in when nowhere better is named
export const DEFAULT_ENTRY = '/dashboard'
const LOGIN_PATH = '/login'

/**
 * The login page to send someone to, remembering where they were: the route goes into
 * ?redirect= as a full path (query included), so that signing in again lands back on the very
 * page they were sent away from. On the login page already, there is nothing to come back to.
 */
export function loginLocation (route) {
  const fullPath = route && (route.fullPath || route.path)
  const back = typeof fullPath === 'string' && fullPath.indexOf(LOGIN_PATH) !== 0 ? fullPath : ''
  return back ? { path: LOGIN_PATH, query: { redirect: back } } : { path: LOGIN_PATH }
}

/**
 * The in-app path ?redirect= names, or the default entry. Only a path of this app is accepted:
 * it has to start with a single slash. "//host" is protocol-relative and "http://..." absolute —
 * either would take the browser off the origin — and the login page itself would only bounce back.
 */
export function redirectTarget (query) {
  const target = query && query.redirect
  if (typeof target === 'string' && /^\/(?![/\\])/.test(target) && target.split(/[?#]/)[0] !== LOGIN_PATH) {
    return target
  }
  return DEFAULT_ENTRY
}

/**
 * beforeEach of the router: without a session, every route but the login page is answered with
 * the login page. A guard runs before a route's component is resolved, so the layout — and the
 * pages inside it, with the requests they fire on creation — never mount for an anonymous visitor.
 */
export function authGuard (to, from, next) {
  if (to.path === LOGIN_PATH || hasAuthToken()) {
    next()
    return
  }
  next(loginLocation(to))
}

export function installAuthGuard (router) {
  router.beforeEach(authGuard)
}
