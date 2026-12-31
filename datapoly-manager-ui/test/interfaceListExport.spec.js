// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach } from 'vitest'
import * as httpUtils from '../src/assets/http.js'
import { loadViewOptions } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/interface/list.vue', { '@/assets/http.js': httpUtils })
const methods = view.methods

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// What axios hands over for responseType 'blob': the body is a Blob, error or not
function blobOf (text) {
  return { text: () => Promise.resolve(text) }
}

const attachment = {
  'content-disposition': 'attachment; filename=datapoly_assignments.json',
  'content-type': 'application/json;charset=utf-8'
}
const json = { 'content-type': 'application/json' }

/** The list page around one export call; the request is `request`, a promise. */
function exportPage (request) {
  return Object.assign({}, view.data(), view.methods, {
    idsSelected: [1, 2],
    $http: vi.fn(() => request),
    downloadFile: vi.fn(),
    $alert: vi.fn(),
    $t: key => key,
    $router: { currentRoute: { path: '/interface/list' }, push: vi.fn(() => Promise.resolve()) }
  })
}

describe('interface list: batch export', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('asks for a blob and saves an answer that carries the attachment header as the file', async () => {
    const page = exportPage(Promise.resolve({ data: blobOf('[{"name":"a"}]'), headers: attachment }))
    await methods.handleBatchExport.call(page)
    expect(page.$http).toHaveBeenCalledWith(expect.objectContaining({
      url: '/datapoly/manager/api/v1/assignment/export',
      responseType: 'blob',
      data: JSON.stringify([1, 2])
    }))
    expect(page.downloadFile).toHaveBeenCalledTimes(1)
    const [blob, name] = page.downloadFile.mock.calls[0]
    expect(blob).toBeInstanceOf(Blob)
    expect(name).toBe('datapoly_interfaces.json')
    expect(page.$alert).not.toHaveBeenCalled()
  })

  // Regression: the error body is a Blob too, so neither the interceptor nor the page could
  // read its code — the failure was saved as if it were the file, without a word
  it('an error body without the attachment header is reported and never saved', async () => {
    const page = exportPage(Promise.resolve({
      data: blobOf('{"code":500,"message":"boom"}'),
      status: 200,
      headers: json
    }))
    await methods.handleBatchExport.call(page)
    expect(page.downloadFile).not.toHaveBeenCalled()
    expect(page.$alert).toHaveBeenCalledTimes(1)
    expect(page.$alert.mock.calls[0][0]).toBe('interface.exportFailed' + 'boom')
    expect(page.$alert.mock.calls[0][2]).toEqual(expect.objectContaining({ type: 'error' }))
  })

  it('a non-2xx answer (rejected by the interceptor, body still a Blob) is reported the same way', async () => {
    const page = exportPage(Promise.reject({ data: blobOf('{"code":403,"message":"denied"}'), status: 403 }))
    await methods.handleBatchExport.call(page)
    expect(page.downloadFile).not.toHaveBeenCalled()
    expect(page.$alert.mock.calls[0][0]).toBe('interface.exportFailed' + 'denied')
    expect(page.$router.push).not.toHaveBeenCalled()
  })

  it('a request that gets no answer at all still says that the export failed', async () => {
    const page = exportPage(Promise.reject(undefined))
    await methods.handleBatchExport.call(page)
    expect(page.downloadFile).not.toHaveBeenCalled()
    expect(page.$alert.mock.calls[0][0]).toBe('interface.exportFailed')
  })

  it('a dead session takes the interceptor’s route: popup gate + login page, and no file', async () => {
    const page = exportPage(Promise.reject({ data: blobOf('{"code":401,"message":"expired"}'), status: 401 }))
    await methods.handleBatchExport.call(page)
    expect(page.downloadFile).not.toHaveBeenCalled()
    expect(page.$alert).not.toHaveBeenCalled()
    // the 401 handling names the page the user was on, so that signing in again returns there
    expect(page.$router.push).toHaveBeenCalledWith({ path: '/login', query: { redirect: '/interface/list' } })
  })

  // The UI may run cross-origin from the manager (npm run dev does): CORS then keeps the
  // attachment header from JS, so the header alone would condemn every successful export
  it('without the header, a JSON array is still recognised as the file', async () => {
    const page = exportPage(Promise.resolve({ data: blobOf('[{"id":1},{"id":2}]'), headers: {} }))
    await methods.handleBatchExport.call(page)
    expect(page.downloadFile).toHaveBeenCalledTimes(1)
    expect(page.$alert).not.toHaveBeenCalled()
  })
})

describe('interface list: import failure text', () => {
  // Regression: the rejection was appended as an object (`[object Object]`)
  it('a non-ResultEntity failure names its message, not the object', async () => {
    const page = { $t: key => key, $message: Object.assign(vi.fn(), { error: vi.fn() }), $http: vi.fn() }
    page.$http.mockRejectedValueOnce({ status: 502, data: 'Bad Gateway' })
    methods.handleFileUpload.call(page, { file: new Blob(['{}']) })
    await flush()
    expect(page.$message.error).toHaveBeenLastCalledWith('interface.importFailed')
    page.$http.mockRejectedValueOnce(new Error('Network Error'))
    methods.handleFileUpload.call(page, { file: new Blob(['{}']) })
    await flush()
    expect(page.$message.error).toHaveBeenLastCalledWith('interface.importFailed' + 'Network Error')
  })
})
