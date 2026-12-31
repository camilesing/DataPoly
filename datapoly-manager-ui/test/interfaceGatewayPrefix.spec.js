// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions, httpOf } from './helpers/sfcScript'
import zh from '../src/lang/zh-CN.js'
import en from '../src/lang/en-US.js'

const view = loadViewOptions('../../src/views/interface/common.vue')
const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// jsdom leaves window.alert unimplemented; the failure branch calls it
let nativeAlert
beforeAll(() => {
  nativeAlert = window.alert
  window.alert = vi.fn()
})
afterAll(() => {
  window.alert = nativeAlert
})

/** The interface form while /node/prefix is answered with `request` (a promise). */
function pageOf (request) {
  return {
    gatewayApiPrefix: 'http://gw.example:8091/api/',
    gatewayPrefixLoaded: false,
    $t: key => key,
    $http: httpOf(vi.fn(() => request))
  }
}

describe('interface form: the prefix of the interface address', () => {
  // Regression: whenever /node/prefix could not be read (gateway not registered, no NODE:R) the
  // address fell back to http://127.0.0.1:8081/api/ — a host that does not exist
  it('starts empty: no address the page made up', () => {
    expect(view.data.call({ $t: key => key }).gatewayApiPrefix).toBe('')
    expect(source).not.toMatch(/127\.0\.0\.1/)
  })

  it('is the one /node/prefix delivers', async () => {
    const page = pageOf(Promise.resolve({ data: { code: 0, data: 'http://gw.example:8091/api/' } }))

    view.methods.loadGateway.call(page)
    await flush()

    expect(page.gatewayApiPrefix).toBe('http://gw.example:8091/api/')
    expect(page.gatewayPrefixLoaded).toBe(true)
  })

  it('stays empty when the gateway is not registered', async () => {
    const page = pageOf(Promise.resolve({ data: { code: 500, message: 'gateway not registered' } }))

    view.methods.loadGateway.call(page)
    await flush()

    expect(page.gatewayApiPrefix).toBe('')
    expect(page.gatewayPrefixLoaded).toBe(true)
  })

  it('and when the caller is not allowed to read it (no NODE:R)', async () => {
    const page = pageOf(Promise.resolve({ data: { code: 403, message: 'denied' } }))

    view.methods.loadGateway.call(page)
    await flush()

    expect(page.gatewayApiPrefix).toBe('')
    expect(page.gatewayPrefixLoaded).toBe(true)
  })

  it('and when the request dies on the wire', async () => {
    const page = pageOf(Promise.reject(new Error('down')))

    view.methods.loadGateway.call(page)
    await flush()

    expect(page.gatewayApiPrefix).toBe('')
    expect(page.gatewayPrefixLoaded).toBe(true)
  })

  it('the empty address comes with a hint, in both languages, shown once the answer is in', () => {
    expect(zh.common2.gatewayUnconfigured).toBe('网关地址未配置')
    expect(en.common2.gatewayUnconfigured).toBe('Gateway address is not configured')
    expect(source).toMatch(
      /v-if="gatewayPrefixLoaded && !gatewayApiPrefix"\s+class="interface-path-hint">\{\{ \$t\('common2\.gatewayUnconfigured'\) \}\}/)
    // the prepend of the path input is only rendered when there is a prefix to show
    expect(source).toMatch(/<template v-if="gatewayApiPrefix"\s+slot="prepend">\{\{ gatewayApiPrefix \}\}<\/template>/)
  })
})
