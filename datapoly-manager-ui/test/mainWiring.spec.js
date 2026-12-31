// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { installPopupGate } from '../src/utils/popupGate.js'
import { setupHttpInterceptors } from '../src/assets/http.js'

// jsdom replaces the global URL with its own class, which node:fs refuses
const main = readFileSync(new NodeURL('../src/main.js', import.meta.url), 'utf8')
const routerSource = readFileSync(new NodeURL('../src/router/index.js', import.meta.url), 'utf8')

// The guard cannot be imported here (the router module resolves the '@extension' build alias),
// so its wiring is read from the source and its behaviour is covered by test/routeGuard.spec.js
describe('main.js / router: the login guard is part of what the app mounts', () => {
  it('is installed on the router the app is created with, before it is handed out', () => {
    expect(routerSource).toMatch(/installAuthGuard\(constantRouter\);\s*\n\s*export default constantRouter;/)
  })

  it('the router keeps the hooks the extension and the unknown URLs rely on', () => {
    expect(routerSource).toContain('...extension.routes')
    expect(routerSource).toMatch(/path: '\*',\s*\n\s*redirect: '\/dashboard'/)
  })

  it('main.js asks authStorage whether there is a session — nobody reads the token key alone', () => {
    expect(main).toMatch(/import \{ hasAuthToken \} from '\.\/utils\/authStorage'/)
    expect(main).toMatch(/if \(hasAuthToken\(\)\)/)
    expect(main).not.toMatch(/localStorage\.(getItem|setItem|removeItem)\('token'\)/)
  })
})

describe('main.js: error toasts of the HTTP layer go through the popup gate', () => {
  // Regression: the interceptors were handed the raw ElementUI.Message, which the gate does not
  // wrap — one toast per failed request of a burst, the very thing the gate exists to prevent
  it('the gate is installed first, and the interceptors toast through Vue.prototype.$message', () => {
    const gate = main.indexOf('installPopupGate(Vue)')
    const interceptors = main.indexOf('setupHttpInterceptors(axios, router,')
    expect(gate).toBeGreaterThan(-1)
    expect(interceptors).toBeGreaterThan(gate)
    expect(main).toMatch(/setupHttpInterceptors\(axios, router, message => Vue\.prototype\.\$message\.error\(message\)\)/)
  })

  it('what that expression buys: a burst of identical failures shows one toast', async () => {
    // the same sequence as main.js — element-ui hangs the typed toasts on the Message function
    const raw = Object.assign(vi.fn(), { error: vi.fn() })
    const Vue = { prototype: { $message: raw, $alert: vi.fn(() => Promise.resolve()) } }
    installPopupGate(Vue)
    const axios = { interceptors: { request: { use: vi.fn() }, response: { use: vi.fn() } } }
    setupHttpInterceptors(
      axios,
      { currentRoute: { path: '/dashboard' }, push: vi.fn(() => Promise.resolve()) },
      message => Vue.prototype.$message.error(message)
    )
    const [, responseError] = axios.interceptors.response.use.mock.calls[0]

    await responseError({ response: { data: { code: 403, message: 'denied' }, status: 403 } })
    await responseError({ response: { data: { code: 403, message: 'denied' }, status: 403 } })
    expect(raw.error).toHaveBeenCalledTimes(1)
  })
})
