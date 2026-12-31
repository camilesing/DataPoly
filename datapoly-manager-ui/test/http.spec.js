// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { setHeader, redirectToLoginIfAuthError, setupHttpInterceptors } from '../src/assets/http.js'

// 注册拦截器的伪 axios：捕获 use() 调用以便直接驱动各 handler
function registerInterceptors (router) {
  const notify = vi.fn()
  const axios = {
    interceptors: {
      request: { use: vi.fn() },
      response: { use: vi.fn() }
    }
  }
  setupHttpInterceptors(axios, router, notify)
  const [requestOk] = axios.interceptors.request.use.mock.calls[0]
  const [responseOk, responseError] = axios.interceptors.response.use.mock.calls[0]
  return { requestOk, responseOk, responseError, notify }
}

// The router as http.js reads it: where the user is (path, and fullPath with its query)
function fakeRouter (path, fullPath) {
  return {
    currentRoute: { path: path, fullPath: fullPath || path },
    push: vi.fn(() => Promise.resolve())
  }
}

describe('setHeader', () => {
  it('普通对象 headers 直接赋值', () => {
    const config = { headers: {} }
    setHeader(config, 'Accept-Language', 'zh-CN')
    expect(config.headers['Accept-Language']).toBe('zh-CN')
  })

  it('axios 1.x 的 AxiosHeaders 实例走 set()（大小写不敏感）', () => {
    const store = {}
    const config = { headers: { set: vi.fn((k, v) => { store[k.toLowerCase()] = v }) } }
    setHeader(config, 'Accept-Language', 'en-US')
    expect(config.headers.set).toHaveBeenCalledWith('Accept-Language', 'en-US')
    expect(store['accept-language']).toBe('en-US')
  })

  it('headers 缺失时先创建普通对象', () => {
    const config = {}
    setHeader(config, 'Authorization', 'Bearer t')
    expect(config.headers.Authorization).toBe('Bearer t')
  })
})

describe('请求拦截器（token 与语言头）', () => {
  beforeEach(() => {
    sessionStorage.clear()
    localStorage.clear()
  })

  it('有 token 时注入 Bearer Authorization 与 Accept-Language', async () => {
    localStorage.setItem('token', 'abc123')
    localStorage.setItem('locale', 'en-US')
    const { requestOk } = registerInterceptors(fakeRouter('/dashboard'))
    const headers = {}
    const config = await requestOk({ url: '/x', headers: { set: (k, v) => { headers[k.toLowerCase()] = v } } })
    expect(headers.authorization).toBe('Bearer abc123')
    expect(headers['accept-language']).toBe('en-US')
    expect(config.url).toBe('/x')
  })

  it('无 token / 无 locale 时使用默认 zh-CN 且不带 Authorization', async () => {
    const { requestOk } = registerInterceptors(fakeRouter('/dashboard'))
    const headers = {}
    await requestOk({ url: '/x', headers: { set: (k, v) => { headers[k.toLowerCase()] = v } } })
    expect(headers.authorization).toBeUndefined()
    expect(headers['accept-language']).toBe('zh-CN')
  })
})

describe('响应拦截器（鉴权跳转与 ResultEntity 归一化）', () => {
  it('2xx 响应体 code=401 时跳转登录页且原样返回响应', () => {
    const router = fakeRouter('/dashboard')
    const { responseOk } = registerInterceptors(router)
    const res = { data: { code: 401, message: 'expired' } }
    expect(responseOk(res)).toBe(res)
    expect(router.push).toHaveBeenCalledWith({ path: '/login', query: { redirect: '/dashboard' } })
  })

  it('已在登录页时不再重复跳转', () => {
    const router = fakeRouter('/login')
    redirectToLoginIfAuthError({ code: 401 }, router, vi.fn())
    expect(router.push).not.toHaveBeenCalled()
  })

  it('业务 404 弹出错误消息而不是登出', () => {
    const notify = vi.fn()
    redirectToLoginIfAuthError({ code: 404, message: '资源不存在' }, fakeRouter('/dashboard'), notify)
    expect(notify).toHaveBeenCalledWith('资源不存在')
    redirectToLoginIfAuthError({ code: 404 }, fakeRouter('/dashboard'), notify)
    expect(notify).toHaveBeenLastCalledWith('Not Found')
  })

  it('403 是权限不足而不是登录失效：弹错误、留在当前页', () => {
    const notify = vi.fn()
    const router = fakeRouter('/datasource/list')
    redirectToLoginIfAuthError({ code: 403, message: '无权访问: DATASOURCE/C' }, router, notify)
    expect(router.push).not.toHaveBeenCalled()
    expect(notify).toHaveBeenCalledWith('无权访问: DATASOURCE/C')
    // 兜底文案：后端 message 缺失时不弹空白
    redirectToLoginIfAuthError({ code: 403 }, fakeRouter('/datasource/list'), notify)
    expect(notify).toHaveBeenLastCalledWith('Access denied')
  })

  it('非 2xx 带 ResultEntity 体归一化为 resolve({data})', async () => {
    const router = fakeRouter('/dashboard')
    const { responseError } = registerInterceptors(router)
    const body = { code: 7, message: '业务失败' }
    const headers = { 'x-trace': '1' }
    const normalized = await responseError({ response: { data: body, status: 500, headers } })
    expect(normalized).toEqual({ data: body, status: 500, headers })
  })

  // Regression: a dead session left its local copy in localStorage and sent the user to a bare
  // /login: signing in again landed on the dashboard whatever page they were working on
  it('401：清掉本地登录态（只清登录态的键），并带着当前页面去登录页', async () => {
    localStorage.setItem('token', 'dead')
    localStorage.setItem('username', 'bob')
    localStorage.setItem('locale', 'en-US')
    const router = fakeRouter('/interface/list')
    const { responseError } = registerInterceptors(router)

    await responseError({ response: { data: { code: 401, message: 'expired' }, status: 401 } })

    expect(localStorage.getItem('token')).toBeNull()
    expect(localStorage.getItem('username')).toBeNull()
    expect(localStorage.getItem('locale')).toBe('en-US')
    expect(router.push).toHaveBeenCalledWith({ path: '/login', query: { redirect: '/interface/list' } })
  })

  it('401：回跳目标是带查询串的完整路径', () => {
    const router = fakeRouter('/interface/detail', '/interface/detail?id=7&commitId=9')

    redirectToLoginIfAuthError({ code: 401 }, router, vi.fn())

    expect(router.push).toHaveBeenCalledWith({ path: '/login', query: { redirect: '/interface/detail?id=7&commitId=9' } })
  })

  it('已在登录页时的 401：既不跳转，也不清登录态', () => {
    localStorage.setItem('token', 'tok')
    const router = fakeRouter('/login')

    redirectToLoginIfAuthError({ code: 401 }, router, vi.fn())

    expect(router.push).not.toHaveBeenCalled()
    expect(localStorage.getItem('token')).toBe('tok')
  })

  it('403 与业务 404 不是登录失效：登录态原样保留', () => {
    localStorage.setItem('token', 'tok')
    const notify = vi.fn()

    redirectToLoginIfAuthError({ code: 403, message: 'denied' }, fakeRouter('/dashboard'), notify)
    redirectToLoginIfAuthError({ code: 404, message: 'gone' }, fakeRouter('/dashboard'), notify)

    expect(localStorage.getItem('token')).toBe('tok')
  })

  // Regression: these were rejected as the raw response and undefined — no message, and no page looked
  // at them — so a gateway 502 or a dropped connection left the user without any feedback at all
  it('非 ResultEntity 错误（无 code 字段）reject 一个带 message 的 Error，提示一次，并带上 response', async () => {
    const { responseError, notify } = registerInterceptors(fakeRouter('/dashboard'))
    const resp = { data: 'Bad Gateway', status: 502 }
    await expect(responseError({ response: resp })).rejects.toMatchObject({
      message: 'HTTP 502', status: 502, response: resp
    })
    expect(notify).toHaveBeenCalledWith('HTTP 502')
  })

  it('网络错误（无 response）reject 一个带 message 的 Error', async () => {
    const { responseError, notify } = registerInterceptors(fakeRouter('/dashboard'))
    await expect(responseError(new Error('network'))).rejects.toMatchObject({
      message: 'Network error or timeout', status: undefined, response: undefined
    })
    expect(notify).toHaveBeenCalledWith('Network error or timeout')
  })
})
