// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL, fileURLToPath } from 'node:url'
import { createRequire } from 'node:module'
import { authGuard, installAuthGuard, loginLocation, redirectTarget, DEFAULT_ENTRY } from '../src/utils/authGuard.js'
import { setAuth, clearAuth } from '../src/utils/authStorage.js'

// A real router (vue-router 3, abstract mode) carrying the guard: the test is about where a
// navigation ends, which only the router itself can say
const nodeRequire = createRequire(import.meta.url)
const Vue = nodeRequire('vue')
const Router = nodeRequire('vue-router')
Vue.config.productionTip = false
Vue.config.devtools = false
Vue.use(Router)

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// A lazy page component: the spy records its name once the router gets as far as loading it
function lazyPage (onResolve, name) {
  return () => {
    onResolve(name)
    return Promise.resolve({ render: h => h('div') })
  }
}

function routerOf () {
  const onResolve = vi.fn()
  const blank = { render: h => h('div') }
  const router = new Router({
    mode: 'abstract',
    routes: [
      {
        path: '/',
        component: blank,
        children: [
          { path: 'dashboard', component: lazyPage(onResolve, 'dashboard') },
          { path: 'interface/detail', component: lazyPage(onResolve, 'interface/detail') }
        ]
      },
      { path: '/login', component: lazyPage(onResolve, 'login') },
      { path: '*', redirect: '/dashboard' }
    ]
  })
  installAuthGuard(router)
  return { router, onResolve }
}

async function go (router, to) {
  router.push(to).catch(() => {})
  await flush()
  await flush()
  return router.currentRoute
}

beforeEach(() => {
  localStorage.clear()
})

describe('the login guard of the router', () => {
  // Regression: there was no guard at all. An anonymous visitor was let into the layout, which
  // mounted and fired every request of the page — each answered with a 401 — before the
  // interceptor's jump to /login
  it('an anonymous visitor is sent to the login page, remembering the page it asked for', async () => {
    const { router } = routerOf()

    const route = await go(router, '/interface/detail?id=7')

    expect(route.path).toBe('/login')
    expect(route.query).toEqual({ redirect: '/interface/detail?id=7' })
    expect(route.fullPath).toBe('/login?redirect=%2Finterface%2Fdetail%3Fid%3D7')
  })

  it('before the page is so much as loaded: of it nothing is resolved, only the login page is', async () => {
    const { router, onResolve } = routerOf()

    await go(router, '/interface/detail?id=7')

    expect(onResolve.mock.calls).toEqual([['login']])
  })

  it('with a session, the same visit ends on the page it asked for', async () => {
    setAuth('token', 'tok-1')
    const { router, onResolve } = routerOf()

    const route = await go(router, '/interface/detail?id=7')

    expect(route.fullPath).toBe('/interface/detail?id=7')
    expect(onResolve.mock.calls).toEqual([['interface/detail']])
  })

  it('the login page itself is open to everyone, signed in or not', async () => {
    const anonymous = routerOf()
    expect((await go(anonymous.router, '/login')).path).toBe('/login')

    setAuth('token', 'tok-1')
    const signedIn = routerOf()
    expect((await go(signedIn.router, '/login')).path).toBe('/login')
  })

  it('an unknown URL (the catch-all) ends on the login page too', async () => {
    const { router } = routerOf()

    const route = await go(router, '/nowhere')

    expect(route.path).toBe('/login')
    expect(route.query).toEqual({ redirect: '/dashboard' })
  })

  it('signing in closes the loop: ?redirect= takes the visitor back to the page it came from', async () => {
    const { router } = routerOf()
    await go(router, '/interface/detail?id=7')
    expect(router.currentRoute.path).toBe('/login')

    setAuth('token', 'tok-1')
    const route = await go(router, redirectTarget(router.currentRoute.query))

    expect(route.fullPath).toBe('/interface/detail?id=7')
  })

  it('a session that ends is noticed on the next navigation', async () => {
    setAuth('token', 'tok-1')
    const { router } = routerOf()
    expect((await go(router, '/dashboard')).path).toBe('/dashboard')

    // (another page than the one showing: a repeated navigation to the same route runs no guard)
    clearAuth()
    expect((await go(router, '/interface/detail?id=7')).path).toBe('/login')
  })
})

describe('redirectTarget: what ?redirect= may name', () => {
  const theDefault = () => redirectTarget({ redirect: 'http://evil.example' })

  it('a path of this app, query and all', () => {
    expect(redirectTarget({ redirect: '/interface/list' })).toBe('/interface/list')
    expect(redirectTarget({ redirect: '/interface/detail?id=7&commitId=9' })).toBe('/interface/detail?id=7&commitId=9')
    expect(redirectTarget({ redirect: '/' })).toBe('/')
  })

  // The target is handed to router.replace: anything but a path of this app could take the
  // browser off the origin
  it.each([
    ['nothing named', undefined],
    ['an empty value', ''],
    ['an absolute URL', 'http://evil.example/phish'],
    ['a protocol-relative URL', '//evil.example'],
    ['a backslash variant of it', '/\\evil.example'],
    ['a relative path', 'dashboard'],
    ['a bare host', 'evil.example'],
    ['the login page', '/login'],
    ['the login page with a query', '/login?redirect=/x'],
    ['a list of values', ['/a', '/b']]
  ])('%s falls back to the dashboard', (_, value) => {
    expect(redirectTarget({ redirect: value })).toBe(DEFAULT_ENTRY)
    expect(redirectTarget(undefined)).toBe(DEFAULT_ENTRY)
  })
})

describe('loginLocation: the login page to send someone to', () => {
  it('carries the full path of where the user was', () => {
    expect(loginLocation({ path: '/interface/detail', fullPath: '/interface/detail?id=7' }))
      .toEqual({ path: '/login', query: { redirect: '/interface/detail?id=7' } })
  })

  it('a route known by its path only (what http.js may be handed)', () => {
    expect(loginLocation({ path: '/dashboard' })).toEqual({ path: '/login', query: { redirect: '/dashboard' } })
  })

  it('nowhere to come back to when there is no route, or the login page itself', () => {
    expect(loginLocation(undefined)).toEqual({ path: '/login' })
    expect(loginLocation({ path: '/login', fullPath: '/login?redirect=/x' })).toEqual({ path: '/login' })
  })
})

describe('authGuard on its own', () => {
  it('lets the login route through and asks for the login page otherwise', () => {
    setAuth('role', 'USER')
    const next = vi.fn()

    // the login route: let through (next() with nothing)
    authGuard({ path: '/login', fullPath: '/login' }, {}, next)
    expect(next.mock.calls).toEqual([[]])

    // any other: answered with the login page
    authGuard({ path: '/setting/firewall', fullPath: '/setting/firewall' }, {}, next)
    expect(next).toHaveBeenLastCalledWith({ path: '/login', query: { redirect: '/setting/firewall' } })
  })
})

describe('the session key belongs to authStorage.js', () => {
  const root = fileURLToPath(new NodeURL('../src', import.meta.url))

  function sourceFiles (dir, out = []) {
    readdirSync(dir).forEach(name => {
      const full = join(dir, name)
      if (statSync(full).isDirectory()) {
        sourceFiles(full, out)
      } else if (/\.(vue|js)$/.test(name)) {
        out.push(full)
      }
    })
    return out
  }

  // Regression: pages and the HTTP layer each decided for themselves whether there was a token
  it('no other source reads or writes a login-state key in storage directly', () => {
    const own = sourceFiles(root)
      .filter(file => !file.endsWith('authStorage.js'))
      .filter(file => /Storage\.(getItem|setItem|removeItem)\(\s*['"](token|username|realname|role|version)['"]/.test(readFileSync(file, 'utf8')))
    expect(own).toEqual([])
  })
})
