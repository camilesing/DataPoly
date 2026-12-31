// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import * as chartTheme from '../src/assets/chart-theme.js'
import { loadViewOptions } from './helpers/sfcScript'

const source = relative => readFileSync(new NodeURL(relative, import.meta.url), 'utf8')

describe('dashboard: the count cards', () => {
  const dashboard = loadViewOptions('../../src/views/dashboard/index.vue', { '@/assets/chart-theme': chartTheme })

  // Regression: the four values started out undefined, and vue-count-to falls back to its
  // own endVal for an undefined one — the cards counted up to 2,017 before the first answer
  // arrived, and stayed there whenever the request failed or was refused
  it('vue-count-to, the cause, still defaults an absent endVal to 2017', () => {
    expect(source('../node_modules/vue-count-to/src/vue-countTo.vue').replace(/\s+/g, ' '))
      .toMatch(/endVal: \{ type: Number, required: false, default: 2017 \}/)
  })

  it('all four counters start at 0', () => {
    expect(dashboard.data().statistics).toEqual({ totalCount: 0, openCount: 0, publishCount: 0, datasourceCount: 0 })
  })

  it('those are exactly the four values the cards show', () => {
    const shown = [...source('../src/views/dashboard/index.vue').matchAll(/:endVal="statistics\.(\w+)"/g)]
      .map(match => match[1])
      .sort()
    expect(shown).toEqual(Object.keys(dashboard.data().statistics).sort())
  })
})

describe('router: folder routes', () => {
  const router = source('../src/router/index.js')

  // A folder record and the path of the child listed first under it
  function folder (path) {
    const start = router.indexOf(`path: '${path}',`)
    const children = router.indexOf('children: [', start)
    const redirect = /redirect: '([^']+)'/.exec(router.slice(start, children))
    const firstChild = /path: '([^']+)'/.exec(router.slice(children))
    return { redirect: redirect && redirect[1], firstChild: firstChild && firstChild[1] }
  }

  // Regression: a folder had no page of its own, so opening it (the breadcrumb's parent
  // entry) rendered its empty wrapper — a blank main area
  it.each(['/interface', '/datasource', '/setting'])('%s redirects to its first child', path => {
    const { redirect, firstChild } = folder(path)
    expect(firstChild).toBeTruthy()
    expect(redirect).toBe(firstChild)
  })
})
