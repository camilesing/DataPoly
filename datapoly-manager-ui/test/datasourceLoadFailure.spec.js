// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { loadViewOptions, httpOf } from './helpers/sfcScript'

const methods = loadViewOptions('../../src/views/datasource/list.vue').methods

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// jsdom leaves window.alert unimplemented; the refused branch calls it
let nativeAlert
beforeAll(() => {
  nativeAlert = window.alert
  window.alert = vi.fn()
})
afterAll(() => {
  window.alert = nativeAlert
})

/** The list page getting `answer`: a response body, or an Error to reject with. */
function pageOf (answer) {
  return {
    keyword: null,
    currentPage: 1,
    pageSize: 10,
    databaseType: [],
    $http: httpOf(vi.fn(() => (answer instanceof Error ? Promise.reject(answer) : Promise.resolve(answer)))),
    $t: key => key,
    $alert: vi.fn()
  }
}

describe('datasource list: a load that fails', () => {
  // Regression: a request that died on the wire (no answer, or one without a body the
  // interceptor recognises) only wrote a line to the console; the page stayed empty without a word
  it('the connection list is reported', async () => {
    const page = pageOf(new Error('Network Error'))

    methods.loadData.call(page)
    await flush()

    expect(page.$alert).toHaveBeenCalledTimes(1)
    expect(page.$alert.mock.calls[0][0]).toBe('datasource.loadFailed')
    expect(page.$alert.mock.calls[0][2]).toEqual(expect.objectContaining({ type: 'error' }))
  })

  it('the database types likewise', async () => {
    const page = pageOf(new Error('Network Error'))

    methods.loadDatabaseTypes.call(page)
    await flush()

    expect(page.$alert).toHaveBeenCalledTimes(1)
    expect(page.$alert.mock.calls[0][0]).toBe('datasource.loadFailed')
  })

  it('an answer refused with a code keeps naming its message', async () => {
    const page = pageOf({ data: { code: 500, message: 'denied' } })

    methods.loadData.call(page)
    await flush()

    expect(page.$alert).not.toHaveBeenCalled()
    expect(window.alert).toHaveBeenLastCalledWith('datasource.loadFailed' + 'denied')
  })
})
