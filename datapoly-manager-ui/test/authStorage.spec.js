// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, beforeEach } from 'vitest'
import { getAuth, setAuth, clearAuth, hasAuthToken } from '../src/utils/authStorage.js'

describe('authStorage（登录态存 localStorage，跨关标签页/关浏览器保留）', () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
  })

  it('setAuth/getAuth 经 localStorage 读写', () => {
    setAuth('token', 'abc123')
    expect(getAuth('token')).toBe('abc123')
    expect(localStorage.getItem('token')).toBe('abc123')
  })

  it('登录态不落在 sessionStorage（一周的会话不能随标签页关闭而丢）', () => {
    setAuth('token', 'abc123')
    expect(sessionStorage.getItem('token')).toBeNull()
  })

  it('clearAuth 清掉全部登录态键', () => {
    setAuth('token', 'abc123')
    setAuth('username', 'admin')
    setAuth('realname', 'admin')
    setAuth('role', 'ADMIN')
    setAuth('version', '1.4.0')

    clearAuth()

    expect(getAuth('token')).toBeNull()
    expect(getAuth('username')).toBeNull()
    expect(getAuth('realname')).toBeNull()
    expect(getAuth('role')).toBeNull()
    expect(getAuth('version')).toBeNull()
  })

  it('clearAuth 不动非登录态键（语言偏好与导航状态各归各的）', () => {
    setAuth('token', 'abc123')
    localStorage.setItem('locale', 'en-US')
    sessionStorage.setItem('activePath', '/dashboard')

    clearAuth()

    expect(localStorage.getItem('locale')).toBe('en-US')
    expect(sessionStorage.getItem('activePath')).toBe('/dashboard')
  })

  // The router's login guard, the HTTP layer and main.js all ask this one function whether there
  // is a session, instead of each reading the key for itself
  it('hasAuthToken：有没有登录态只看 token 这一个键', () => {
    expect(hasAuthToken()).toBe(false)

    setAuth('username', 'bob')
    expect(hasAuthToken()).toBe(false)

    setAuth('token', 'abc123')
    expect(hasAuthToken()).toBe(true)

    clearAuth()
    expect(hasAuthToken()).toBe(false)
  })

  it('setAuth 向本标签页通告这次写入（浏览器自己的 storage 事件只发给其它标签页）', () => {
    // 靠它，登录后才取到的版本号才能到达已经挂载的页头（components/userDropdown）
    const seen = []
    const listener = event => seen.push([event.type, event.key, event.newValue])
    window.addEventListener('storage', listener)
    try {
      setAuth('version', '1.11.0')
    } finally {
      window.removeEventListener('storage', listener)
    }
    expect(seen).toEqual([['storage', 'version', '1.11.0']])
  })
})