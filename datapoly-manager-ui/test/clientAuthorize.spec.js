// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll, beforeEach } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { loadViewOptions, httpOf } from './helpers/sfcScript'

const settingClient = loadViewOptions('../../src/views/setting/client.vue')
const mcpClient = loadViewOptions('../../src/views/mcp/client.vue')
const methods = settingClient.methods

const source = relative => readFileSync(new NodeURL(relative, import.meta.url), 'utf8')
const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// an answer the test keeps in hand until it lets it arrive
function deferred () {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

// jsdom leaves window.alert unimplemented; the failure branches call it
let nativeAlert
beforeAll(() => {
  nativeAlert = window.alert
  window.alert = vi.fn()
})
afterAll(() => {
  window.alert = nativeAlert
})

/** The app-client page as it stands after another app's secret and authorisations were shown. */
function pageOf (answer) {
  return Object.assign(settingClient.data.call({ $t: key => key }), methods, {
    clientSecret: 'the secret of the app shown before',
    selectList: [4, 8],
    clientId: 3,
    ShowSecretDialog: false,
    showAuthDialog: false,
    $t: key => key,
    $http: httpOf(vi.fn(() => (answer instanceof Error ? Promise.reject(answer) : Promise.resolve(answer))))
  })
}

describe('app clients: the secret box', () => {
  // Regression: the box opened on the secret still held from the app shown before. That one was
  // on screen (and could be copied) until the new one arrived, and for good when that failed
  it('opens empty, and stays empty when the secret cannot be read', async () => {
    const page = pageOf({ data: { code: 500, message: 'denied' } })

    methods.handleShowSecret.call(page, 0, { id: 9 })
    expect(page.ShowSecretDialog).toBe(true)
    expect(page.clientSecret).toBe('')

    await flush()
    expect(page.clientSecret).toBe('')
    expect(window.alert).toHaveBeenLastCalledWith('message.operationFailed' + 'denied')
  })

  it('shows the secret that was asked for', async () => {
    const page = pageOf({ data: { code: 0, data: 's-9' } })

    methods.handleShowSecret.call(page, 0, { id: 9 })
    await flush()

    expect(page.clientSecret).toBe('s-9')
  })

  // Regression: closed while its request was still on its way, the answer that arrived later put
  // the plaintext back into the component's state — and there it stayed
  it('closed before the answer arrives: the late answer is not written back', async () => {
    window.alert.mockClear()
    const page = pageOf()
    const read = deferred()
    page.$http.get.mockReturnValueOnce(read.promise)

    methods.handleShowSecret.call(page, 0, { id: 9 })
    methods.clearSecret.call(page)
    read.resolve({ data: { code: 0, data: 's-9' } })
    await flush()

    expect(page.clientSecret).toBe('')
    expect(window.alert).not.toHaveBeenCalled()
  })

  // Regression: reopened for another app while the read of the app before was still on its way,
  // and that answer came in first: it was shown under the name of the app opened now
  it('reopened for another app: the answer of the app before does not land in its box', async () => {
    const page = pageOf()
    const of9 = deferred()
    page.$http.get.mockReturnValueOnce(of9.promise)
      .mockReturnValueOnce(Promise.resolve({ data: { code: 0, data: 's-10' } }))

    methods.handleShowSecret.call(page, 0, { id: 9 })
    methods.clearSecret.call(page)
    methods.handleShowSecret.call(page, 0, { id: 10 })
    await flush()
    expect(page.clientSecret).toBe('s-10')

    of9.resolve({ data: { code: 0, data: 's-9' } })
    await flush()
    expect(page.clientSecret).toBe('s-10')
  })

  // Regression: closed, the plaintext stayed in the component's state
  it('closing it takes the secret out of the component', () => {
    const page = pageOf()
    methods.clearSecret.call(page)
    expect(page.clientSecret).toBe('')

    const dialog = source('../src/views/setting/client.vue')
    expect(dialog).toMatch(/<el-dialog :title="\$t\('setting\.viewSecret'\)"[^>]*@close="clearSecret"/)
  })
})

describe('app clients: the authorisation box', () => {
  // Regression: the endpoint answers the array itself, so a failure came back as {code, message}.
  // Iterating that threw inside the callback: nothing was said, the box showed every group
  // unticked, and saving it wiped the app's authorisations
  it('a failure body is reported and becomes no selection', async () => {
    const page = pageOf({ data: { code: 500, message: 'denied' } })

    methods.handleAuthorize.call(page, 0, { id: 9 })
    await flush()

    expect(window.alert).toHaveBeenLastCalledWith('message.operationFailed' + 'denied')
    expect(page.selectList).toEqual([4, 8])
    expect(page.clientId).toBe(3)
    expect(page.showAuthDialog).toBe(false)
  })

  it('a request that dies on the wire', async () => {
    const page = pageOf(new Error('down'))

    methods.handleAuthorize.call(page, 0, { id: 9 })
    await flush()

    expect(window.alert).toHaveBeenLastCalledWith('message.operationFailed')
    expect(page.selectList).toEqual([4, 8])
    expect(page.showAuthDialog).toBe(false)
  })

  it('the list of groups opens the box with them ticked', async () => {
    const page = pageOf({ data: [{ id: 1 }, { id: 2 }] })

    methods.handleAuthorize.call(page, 0, { id: 9 })
    await flush()

    expect(page.showAuthDialog).toBe(true)
    expect(page.clientId).toBe(9)
    expect(page.selectList).toEqual([1, 2])
  })
})

describe('MCP clients: the token box', () => {
  // Regression: closed, the token stayed in the component's state, and so did the two
  // addresses that carry it
  it('closing it takes the token and its addresses out of the component', () => {
    const page = Object.assign(mcpClient.data.call({ $t: key => key }), {
      clientTokenValue: 'tok',
      serverSseUrlAddress: '/mcp/sse?token=tok',
      serverStreamUrlAddress: '/mcp?token=tok'
    })
    mcpClient.methods.clearToken.call(page)
    expect(page.clientTokenValue).toBe('')
    expect(page.serverSseUrlAddress).toBe('')
    expect(page.serverStreamUrlAddress).toBe('')

    const dialog = source('../src/views/mcp/client.vue')
    expect(dialog).toMatch(/<el-dialog :title="\$t\('mcp\.view'\)"[^>]*@close="clearToken"/)
  })

  const TOKEN_OF = id => '/datapoly/manager/api/v1/mcp/client/token/' + id
  const ENDPOINT = '/datapoly/manager/api/v1/mcp/client/endpoint'
  const token = value => ({ data: { code: 0, data: value } })
  const addresses = { data: { code: 0, data: { sseAddrPrefix: '/mcp/sse?token=', streamAddrPrefix: '/mcp?token=' } } }

  /** The MCP client page with the token box of nobody open; `$http` is the spy. */
  function tokenPage () {
    return Object.assign(mcpClient.data.call({ $t: key => key }), mcpClient.methods, {
      $t: key => key,
      $http: httpOf(vi.fn())
    })
  }

  beforeEach(() => {
    window.alert.mockClear()
  })

  it('closed before the answer arrives: the late answer writes nothing back and reopens nothing', async () => {
    const page = tokenPage()
    const of5 = deferred()
    page.$http.mockReturnValueOnce(of5.promise)

    mcpClient.methods.handleShowToken.call(page, 0, { id: 5 })
    mcpClient.methods.clearToken.call(page)
    of5.resolve(token('tok-5'))
    await flush()

    expect(page.ShowTokenDialog).toBe(false)
    expect(page.clientTokenValue).toBe('')
    expect(page.serverSseUrlAddress).toBe('')
    // the out-of-date token never asked for its addresses
    expect(page.$http.mock.calls.map(call => call[0].url)).toEqual([TOKEN_OF(5)])
    expect(window.alert).not.toHaveBeenCalled()
  })

  // Regression: clients 5 and 6 were clicked before either answer arrived, and 5's answer came
  // first: it opened the box on a client nobody was waiting for any more — and 6's answer, once
  // that box was closed, put 6's token back into the component and reopened the box on it
  it('two clients clicked in a row: the answer of the click before opens nothing', async () => {
    const page = tokenPage()
    const of5 = deferred()
    const of6 = deferred()
    page.$http.mockReturnValueOnce(of5.promise)
      .mockReturnValueOnce(of6.promise)
      .mockReturnValueOnce(Promise.resolve(addresses))

    mcpClient.methods.handleShowToken.call(page, 0, { id: 5 })
    mcpClient.methods.handleShowToken.call(page, 0, { id: 6 })
    of5.resolve(token('tok-5'))
    await flush()
    expect(page.ShowTokenDialog).toBe(false)
    expect(page.clientTokenValue).toBe('')

    of6.resolve(token('tok-6'))
    await flush()
    expect(page.ShowTokenDialog).toBe(true)
    expect(page.clientTokenValue).toBe('tok-6')
    expect(page.serverSseUrlAddress).toBe('/mcp/sse?token=tok-6')
    // the token of the click before never asked for its addresses
    expect(page.$http.mock.calls.map(call => call[0].url)).toEqual([TOKEN_OF(5), TOKEN_OF(6), ENDPOINT])
  })

  it('two clients clicked in a row: the answer of the click before arrives last, and is dropped', async () => {
    const page = tokenPage()
    const of5 = deferred()
    const of6 = deferred()
    page.$http.mockReturnValueOnce(of5.promise)
      .mockReturnValueOnce(of6.promise)
      .mockReturnValueOnce(Promise.resolve(addresses))

    mcpClient.methods.handleShowToken.call(page, 0, { id: 5 })
    mcpClient.methods.handleShowToken.call(page, 0, { id: 6 })
    of6.resolve(token('tok-6'))
    await flush()
    expect(page.ShowTokenDialog).toBe(true)
    expect(page.clientTokenValue).toBe('tok-6')
    expect(page.serverSseUrlAddress).toBe('/mcp/sse?token=tok-6')

    of5.resolve(token('tok-5'))
    await flush()
    expect(page.clientTokenValue).toBe('tok-6')
    expect(page.serverSseUrlAddress).toBe('/mcp/sse?token=tok-6')
    expect(page.$http).toHaveBeenCalledTimes(3)
  })

  it('closed while its addresses are still on their way: they do not come back with the answer', async () => {
    const page = tokenPage()
    const addressesOf = deferred()
    page.$http.mockReturnValueOnce(Promise.resolve(token('tok-5')))
      .mockReturnValueOnce(addressesOf.promise)

    mcpClient.methods.handleShowToken.call(page, 0, { id: 5 })
    await flush()
    expect(page.ShowTokenDialog).toBe(true)

    mcpClient.methods.clearToken.call(page)
    addressesOf.resolve(addresses)
    await flush()

    expect(page.serverSseUrlAddress).toBe('')
    expect(page.serverStreamUrlAddress).toBe('')
  })

  it('a failure of a read that is out of date is not reported', async () => {
    const page = tokenPage()
    const of5 = deferred()
    page.$http.mockReturnValueOnce(of5.promise)

    mcpClient.methods.handleShowToken.call(page, 0, { id: 5 })
    mcpClient.methods.clearToken.call(page)
    of5.resolve({ data: { code: 500, message: 'boom' } })
    await flush()

    expect(window.alert).not.toHaveBeenCalled()
    expect(page.ShowTokenDialog).toBe(false)
  })

  it('the token and its addresses still arrive for the client whose box stays open', async () => {
    const page = tokenPage()
    page.$http.mockReturnValueOnce(Promise.resolve(token('tok-5')))
      .mockReturnValueOnce(Promise.resolve(addresses))

    mcpClient.methods.handleShowToken.call(page, 0, { id: 5 })
    await flush()

    expect(page.ShowTokenDialog).toBe(true)
    expect(page.clientTokenValue).toBe('tok-5')
    expect(page.serverSseUrlAddress).toBe('/mcp/sse?token=tok-5')
    expect(page.serverStreamUrlAddress).toBe('/mcp?token=tok-5')
  })
})
