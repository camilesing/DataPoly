// Use of this source code is governed by a BSD license
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { installPopupGate } from '../src/utils/popupGate.js'
import { setupHttpInterceptors } from '../src/assets/http.js'

// jsdom replaces the global URL with its own class, which node:fs refuses
const main = readFileSync(new NodeURL('../src/main.js', import.meta.url), 'utf8')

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
