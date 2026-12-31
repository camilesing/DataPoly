// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach } from 'vitest'
import * as authStorage from '../src/utils/authStorage.js'
import * as permissions from '../src/utils/permissions.js'
import * as authGuard from '../src/utils/authGuard.js'
import * as popupGate from '../src/utils/popupGate.js'
import { loadViewOptions, httpOf } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/login/index.vue', {
  '@/utils/authStorage': authStorage,
  '@/utils/permissions': permissions,
  '@/utils/popupGate': popupGate,
  '@/utils/authGuard': authGuard
})

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

const signedIn = {
  data: { code: 0, data: { accessToken: 'tok-1', realName: 'Alice', role: 'USER' } }
}

/**
 * The login page answering the sign-in itself with `signedIn` and the version request
 * with `version`: a promise, or an Error to reject with.
 */
function loginPage (version, redirect) {
  const http = httpOf(request => {
    if (request && request.url === '/user/login') {
      return Promise.resolve(signedIn)
    }
    return version instanceof Error ? Promise.reject(version) : Promise.resolve(version)
  })
  return {
    loginForm: { username: 'alice', password: 'secret' },
    errors: {},
    loading: false,
    $http: http,
    $t: key => key,
    $message: vi.fn(),
    // the page the login form is on: ?redirect= names where the visitor was sent away from
    $route: { path: '/login', query: redirect ? { redirect: redirect } : {} },
    $router: { push: vi.fn(() => Promise.resolve()), replace: vi.fn(() => Promise.resolve()) },
    showMessageBox: vi.fn(),
    validateForm: view.methods.validateForm,
    resetLoading: view.methods.resetLoading
  }
}

describe('login page: entering the app does not depend on the version request', () => {
  beforeEach(() => {
    localStorage.clear()
    permissions.__resetForTest()
  })

  // Regression: the navigation lived inside the “code === 0” branch of /health/version, so a
  // signed-in user stayed on the login page whenever that request failed or was refused
  it('navigates to the dashboard although the version request fails', async () => {
    const page = loginPage(new Error('down'))
    view.methods.handleLogin.call(page)
    await flush()
    expect(authStorage.getAuth('token')).toBe('tok-1')
    expect(authStorage.getAuth('role')).toBe('USER')
    // replace, so that going back from the app does not land on the login page again
    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/dashboard' })
    expect(page.$router.push).not.toHaveBeenCalled()
    expect(page.$message).toHaveBeenCalledWith('login.loginSuccess')
    // the version stays unset rather than being invented
    expect(authStorage.getAuth('version')).toBeNull()
  })

  it('navigates as well when the version is refused with an error code, and shows its message', async () => {
    const page = loginPage({ data: { code: 403, message: 'no version for you' } })
    view.methods.handleLogin.call(page)
    await flush()
    // replace, so that going back from the app does not land on the login page again
    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/dashboard' })
    expect(page.$router.push).not.toHaveBeenCalled()
    expect(page.$message).toHaveBeenLastCalledWith('no version for you')
  })

  it('stores the version for the header when the request succeeds', async () => {
    const page = loginPage({ data: { code: 0, data: '1.11.0' } })
    view.methods.handleLogin.call(page)
    await flush()
    expect(authStorage.getAuth('version')).toBe('1.11.0')
    // replace, so that going back from the app does not land on the login page again
    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/dashboard' })
    expect(page.$router.push).not.toHaveBeenCalled()
  })

  it('a refused sign-in stays on the page and unlocks the button', async () => {
    const page = loginPage(new Error('down'))
    page.$http = httpOf(() => Promise.resolve({ data: { code: 500, message: 'bad password' } }))
    view.methods.handleLogin.call(page)
    await flush()
    expect(page.loading).toBe(false)
    expect(page.$router.push).not.toHaveBeenCalled()
    expect(page.showMessageBox).toHaveBeenLastCalledWith('login.loginError' + 'bad password')
  })

  // Regression: a rejection that is an object (or nothing at all) was appended as it was
  it('a sign-in request that fails on the wire reports its message, not `[object Object]`', async () => {
    const page = loginPage(new Error('down'))
    page.$http = httpOf(() => Promise.reject(new Error('Network Error')))
    view.methods.handleLogin.call(page)
    await flush()
    expect(page.showMessageBox).toHaveBeenLastCalledWith('login.loginError' + 'Network Error')

    page.$http = httpOf(() => Promise.reject({ status: 502 }))
    view.methods.handleLogin.call(page)
    await flush()
    expect(page.showMessageBox).toHaveBeenLastCalledWith('login.loginError' + 'login.connectionFailed')
    expect(page.loading).toBe(false)
  })
})

describe('login page: back to where the visitor was sent away from', () => {
  beforeEach(() => {
    localStorage.clear()
    permissions.__resetForTest()
  })

  // The router's guard and the 401 handling send an anonymous visitor to /login?redirect=<page>;
  // signing in returns them to that page instead of dropping them on the dashboard
  it('follows ?redirect=, query included', async () => {
    const page = loginPage(new Error('down'), '/interface/detail?id=7&commitId=9')
    view.methods.handleLogin.call(page)
    await flush()
    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/interface/detail?id=7&commitId=9' })
  })

  // An address that is not a path of this app would take the browser off the origin
  it.each([
    ['an absolute URL', 'http://evil.example/phish'],
    ['a protocol-relative one', '//evil.example'],
    ['a backslash variant of it', '/\\evil.example'],
    ['a relative path', 'dashboard'],
    ['the login page itself', '/login']
  ])('never follows %s in ?redirect=, and goes to the dashboard', async (_, redirect) => {
    const page = loginPage(new Error('down'), redirect)
    view.methods.handleLogin.call(page)
    await flush()
    expect(page.$router.replace).toHaveBeenCalledWith({ path: '/dashboard' })
  })
})

describe('login page: a failed login is reported every time', () => {
  beforeEach(() => {
    localStorage.clear()
    permissions.__resetForTest()
  })

  // Regression: a second failed login within 3 seconds of closing the first box showed nothing —
  // the popup gate collapsed two prompts of the same text back to back, and the click did nothing
  it('the failure box does not go through the popup gate', async () => {
    const vue = { prototype: { $alert: vi.fn(() => Promise.resolve()), $message: vi.fn() } }
    // the box as Element provides it: the gate wraps the prototype, so the spy is kept by hand
    const raw = vue.prototype.$alert
    popupGate.installPopupGate(vue)
    const page = loginPage(new Error('down'))
    page.$http = httpOf(() => Promise.resolve({ data: { code: 500, message: 'bad password' } }))
    page.showMessageBox = view.methods.showMessageBox

    view.methods.handleLogin.call(page)
    await flush()
    view.methods.handleLogin.call(page)
    await flush()

    const BOX = { type: 'error', confirmButtonText: 'common.confirm' }
    expect(raw).toHaveBeenCalledTimes(2)
    expect(raw).toHaveBeenLastCalledWith('login.loginError' + 'bad password', 'common.error', BOX)

    // and the gate is still in place for everything else: the same text twice shows once
    vue.prototype.$alert('出错了', '提示')
    await Promise.resolve()
    vue.prototype.$alert('出错了', '提示')
    expect(raw).toHaveBeenCalledTimes(3)
  })
})
