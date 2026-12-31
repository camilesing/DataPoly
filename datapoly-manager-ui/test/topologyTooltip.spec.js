// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import * as chartTheme from '../src/assets/chart-theme.js'
import { loadViewOptions } from './helpers/sfcScript'

// ECharts is asked for a link's gradient while the option is built, and for nothing after that
const view = loadViewOptions('../../src/views/setting/topology.vue', {
  echarts: { graphic: { LinearGradient: function () {} } },
  '@/assets/chart-theme': chartTheme
})
const methods = view.methods

// Whoever can register an instance chooses its id and its host. ECharts renders the tooltip as HTML.
const INJECTED = '"><img src=x onerror=alert(1)>'
const INJECTED_ESCAPED = '&quot;&gt;&lt;img src=x onerror=alert(1)&gt;'

const answer = {
  data: {
    code: 0,
    data: [
      {
        instanceId: INJECTED, serviceId: 'DATAPOLY-MANAGER', host: INJECTED, port: 8090,
        memory: INJECTED, cpu: INJECTED, disk: INJECTED
      },
      {
        instanceId: 'gateway-1', serviceId: 'DATAPOLY-GATEWAY', host: '10.0.0.9', port: 8091,
        memory: 41, cpu: 12, disk: 63
      }
    ]
  }
}

/** The page with the answer above on screen: what it last handed ECharts. */
async function optionOf () {
  const page = Object.assign(view.data(), methods, {
    chart: { setOption: vi.fn() },
    $refs: { topologyChart: { clientWidth: 900, clientHeight: 600 } },
    $t: key => key,
    $message: vi.fn(),
    $http: { get: vi.fn(() => Promise.resolve(answer)) }
  })
  await methods.loadNodeData.call(page)
  methods.renderChart.call(page)
  expect(page.chart.setOption).toHaveBeenCalledTimes(1)
  return page.chart.setOption.mock.calls[0][0]
}

describe('topology tooltip: ids and hosts from the registry are text, never markup', () => {
  // Regression: the formatter concatenated them raw into the HTML ECharts renders, so an
  // instance registered under a name like the one above ran its script in the browser of
  // whoever opened the page, an administrator included
  it('a node tooltip shows the id, the host and the usage figures escaped', async () => {
    const option = await optionOf()
    const manager = option.series[0].data.find(item => item.role === 'Manager')
    const html = option.tooltip.formatter({ dataType: 'node', data: manager })

    // name (host:port), and each of the three figures as text and as a bar width
    expect(html.split(INJECTED_ESCAPED)).toHaveLength(8)
    expect(html).toContain(INJECTED_ESCAPED + ':8090')
    // nothing but the tooltip's own markup is left
    expect(html.replace(/<\/?div\b[^>]*>/g, '')).not.toContain('<')
  })

  it('an edge tooltip shows both of its ends escaped', async () => {
    const option = await optionOf()
    const html = option.tooltip.formatter({ dataType: 'edge', data: option.series[0].links[0] })

    expect(html).toContain('>' + INJECTED_ESCAPED + '<')
    expect(html).toContain('>gateway-1<')
    expect(html.replace(/<\/?span\b[^>]*>/g, '')).not.toContain('<')
  })

  it('a plainly named node reads as before', async () => {
    const option = await optionOf()
    const gateway = option.series[0].data.find(item => item.role === 'Gateway')
    const html = option.tooltip.formatter({ dataType: 'node', data: gateway })

    expect(html).toContain('Gateway · 10.0.0.9:8091')
    expect(html).toContain('>41%<')
    expect(html).toContain('width:63%')
  })
})
