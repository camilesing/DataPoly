// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import * as chartTheme from '../src/assets/chart-theme.js'
import { loadViewOptions } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/service/detail.vue', { '@/assets/chart-theme': chartTheme })

// The three ECharts instances the page creates, as stand-ins that record what is done to them
function charts () {
  return {
    statusRatioChart: { resize: vi.fn(), dispose: vi.fn() },
    dailyTrendChart: { resize: vi.fn(), dispose: vi.fn() },
    hourlyTrendChart: { resize: vi.fn(), dispose: vi.fn() }
  }
}

// The page as it stands after mounted(): the charts are created in this order, the statistics
// requests never answer
function detailPage () {
  const ctx = Object.assign({}, view.data.call({ $t: key => key }), view.methods, charts())
  ctx.$echarts = {
    init: vi.fn()
      .mockReturnValueOnce(ctx.statusRatioChart)
      .mockReturnValueOnce(ctx.dailyTrendChart)
      .mockReturnValueOnce(ctx.hourlyTrendChart)
  }
  ctx.$t = key => key
  ctx.$http = { get: vi.fn(() => new Promise(() => {})) }
  ctx.$nextTick = fn => fn()
  view.mounted.call(ctx)
  return ctx
}

beforeEach(() => {
  // mounted schedules one more resize for later: keep it from outliving the test
  vi.useFakeTimers()
})
afterEach(() => {
  vi.clearAllTimers()
  vi.useRealTimers()
})

describe('service detail: charts and the resize listener live as long as the page', () => {
  // Regression: mounted registered the listener and the three instances; nothing ever removed
  // or disposed them, so every visit to the page left another resize handler behind
  it('beforeDestroy removes the listener mounted added and disposes all three charts', () => {
    const added = vi.spyOn(window, 'addEventListener')
    const removed = vi.spyOn(window, 'removeEventListener')
    try {
      const page = detailPage()
      expect(added).toHaveBeenCalledWith('resize', page.resizeStatCharts)
      expect(page.$echarts.init).toHaveBeenCalledTimes(3)

      view.beforeDestroy.call(page)
      expect(removed).toHaveBeenCalledWith('resize', page.resizeStatCharts)
      expect(page.statusRatioChart.dispose).toHaveBeenCalledTimes(1)
      expect(page.dailyTrendChart.dispose).toHaveBeenCalledTimes(1)
      expect(page.hourlyTrendChart.dispose).toHaveBeenCalledTimes(1)
    } finally {
      added.mockRestore()
      removed.mockRestore()
    }
  })

  it('leaves out a chart that was never created', () => {
    const page = detailPage()
    page.statusRatioChart = null
    view.beforeDestroy.call(page)
    expect(page.dailyTrendChart.dispose).toHaveBeenCalledTimes(1)
    expect(page.hourlyTrendChart.dispose).toHaveBeenCalledTimes(1)
  })
})
