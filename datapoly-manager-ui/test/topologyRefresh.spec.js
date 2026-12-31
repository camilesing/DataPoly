// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import * as chartTheme from '../src/assets/chart-theme.js'
import { loadViewOptions } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/setting/topology.vue', {
  echarts: { graphic: { LinearGradient: function () {} } },
  '@/assets/chart-theme': chartTheme
})
const methods = view.methods

const flush = () => new Promise(resolve => setTimeout(resolve, 0))
const REFRESHED = 'setting.refreshSuccess'

/** The page asking for the topology and getting `answer`: a response body, or an Error to reject with. */
function pageOf (answer) {
  return Object.assign(view.data(), methods, {
    chart: { setOption: vi.fn(), clear: vi.fn() },
    $refs: { topologyChart: { clientWidth: 900, clientHeight: 600 } },
    $t: key => key,
    $message: vi.fn(),
    $http: {
      get: vi.fn(() => (answer instanceof Error ? Promise.reject(answer) : Promise.resolve(answer)))
    }
  })
}

const messagesOf = page => page.$message.mock.calls.map(call => call[0].message)

describe('topology: the refresh button', () => {
  // Regression: the load caught its own failures and resolved all the same, and the button's
  // then announced a refresh right over the error it had just shown
  it('announces a refresh when the answer put nodes on screen', async () => {
    const loaded = pageOf({ data: { code: 0, data: [] } })
    await expect(methods.loadNodeData.call(loaded)).resolves.toBe(true)
    expect(loaded.isLoading).toBe(false)

    const page = pageOf({ data: { code: 0, data: [] } })
    methods.refreshData.call(page)
    await flush()
    expect(messagesOf(page)).toEqual([REFRESHED])
  })

  it('a refused answer is reported as that, and not as a refresh', async () => {
    const refused = pageOf({ data: { code: 500, message: 'no nodes for you' } })
    await expect(methods.loadNodeData.call(refused)).resolves.toBe(false)

    const page = pageOf({ data: { code: 500, message: 'no nodes for you' } })
    methods.refreshData.call(page)
    await flush()
    expect(messagesOf(page)).toEqual(['setting.loadFailedTip' + 'no nodes for you'])
  })

  it('a request that dies on the wire', async () => {
    const down = pageOf(new Error('down'))
    await expect(methods.loadNodeData.call(down)).resolves.toBe(false)

    const page = pageOf(new Error('down'))
    methods.refreshData.call(page)
    await flush()
    expect(messagesOf(page)).toEqual(['setting.networkFailed'])
  })

  it('an answer that throws on the way in is no refresh either', async () => {
    const broken = pageOf({ data: { code: 0, data: null } })
    await expect(methods.loadNodeData.call(broken)).resolves.toBe(false)
  })
})
