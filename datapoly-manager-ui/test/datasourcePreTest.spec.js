// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { loadViewOptions, httpOf } from './helpers/sfcScript'
import zh from '../src/lang/zh-CN.js'
import en from '../src/lang/en-US.js'

const view = loadViewOptions('../../src/views/datasource/list.vue')
const methods = view.methods

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// core's ParamMaskUtils.MASK: what the list sends in place of a datasource's password
const MASK = '******'

// The edit dialog of datasource 7, as handleUpdate fills it from a row of the list
const stored = {
  id: 7, name: 'dw', type: 'MySQL', version: '8', url: 'jdbc:mysql://db/dw', username: 'etl',
  password: MASK, poolConfig: {}
}

const PRE_TEST = '/datapoly/manager/api/v1/datasource/preTest'
const TEST_STORED = '/datapoly/manager/api/v1/datasource/test/7'

function pageOf () {
  return {
    databaseType: [],
    $refs: {
      createform: { validate: cb => cb(true) },
      updateform: { validate: cb => cb(true) }
    },
    $http: httpOf(vi.fn(() => Promise.resolve({ data: { code: 0 } }))),
    $t: key => key,
    $alert: vi.fn(),
    handleTest: methods.handleTest
  }
}

const requestsOf = page => page.$http.mock.calls.map(call => call[0])

describe('datasource dialogs: the test button', () => {
  // Regression: the edit form carries the mask, not the password, and preTest tried to log in
  // with it — every datasource that has a password failed its test from the edit dialog
  it('the edit form still carrying the mask tests the connection as stored', async () => {
    const page = pageOf()

    methods.handlePreTest.call(page, stored, 'updateform')
    await flush()

    // nothing of the mask leaves the page
    expect(requestsOf(page)).toEqual([TEST_STORED])
    // and the box says that it was the stored connection that was tested
    expect(page.$alert.mock.calls[0][0]).toBe('datasource.testStoredSuccess')
  })

  // Regression: the message was the plain "connected" — and 确认 then saved a new host, url and
  // username that had never been part of the test
  it('the message of a connection tested as stored says so, and says what was left out', () => {
    // zh: names the stored configuration that was tested, and the edits that took no part
    expect(zh.datasource.testStoredSuccess).toContain('连接成功')
    expect(zh.datasource.testStoredSuccess).toContain('按已保存的配置测试')
    expect(zh.datasource.testStoredSuccess).toContain('未保存的修改未参与')
    expect(en.datasource.testStoredSuccess).toContain('Connection succeeded')
    expect(en.datasource.testStoredSuccess).toContain('tested as saved')
    expect(en.datasource.testStoredSuccess).toContain('unsaved changes were not included')
    // the wording of the two other paths is untouched
    expect(zh.datasource.connectionSuccess).toBe('连接成功')
    expect(en.datasource.connectionSuccess).toBe('Connection Success')
    expect(zh.datasource.testSuccess).toBe('测试连接信息成功')
    expect(en.datasource.testSuccess).toBe('Test connection info successfully')
  })

  it('the two other paths keep their own wording', async () => {
    // a password typed in: the form is what gets tested, and preTest's message says just that
    const typed = pageOf()
    methods.handlePreTest.call(typed, { ...stored, password: 's3cret' }, 'updateform')
    await flush()
    expect(typed.$alert.mock.calls[0][0]).toBe('datasource.testSuccess')

    // a row's own 测试 button: the stored connection, worded as it always was
    const row = pageOf()
    methods.handleTest.call(row, 0, { id: 7 })
    await flush()
    expect(row.$alert.mock.calls[0][0]).toBe('datasource.connectionSuccess')
  })

  it('a password typed in goes to preTest, as before', async () => {
    const page = pageOf()

    methods.handlePreTest.call(page, { ...stored, password: 's3cret' }, 'updateform')
    await flush()

    const [request] = requestsOf(page)
    expect(request.url).toBe(PRE_TEST)
    expect(JSON.parse(request.data).password).toBe('s3cret')
  })

  it('the create form has nothing stored: a mask typed there is sent like any password', async () => {
    const page = pageOf()
    const { id, ...fresh } = stored

    methods.handlePreTest.call(page, fresh, 'createform')
    await flush()

    expect(requestsOf(page)[0].url).toBe(PRE_TEST)
  })
})
