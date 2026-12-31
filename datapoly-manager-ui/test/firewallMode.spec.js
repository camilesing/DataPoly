// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions, httpOf } from './helpers/sfcScript'
import zh from '../src/lang/zh-CN.js'
import en from '../src/lang/en-US.js'

const view = loadViewOptions('../../src/views/setting/firewall.vue')
const methods = view.methods
const source = readFileSync(new NodeURL('../src/views/setting/firewall.vue', import.meta.url), 'utf8')

const flush = () => new Promise(resolve => setTimeout(resolve, 0))

// jsdom leaves window.alert unimplemented; the refused save calls it
let nativeAlert
beforeAll(() => {
  nativeAlert = window.alert
  window.alert = vi.fn()
})
afterAll(() => {
  window.alert = nativeAlert
})

/** The access-control page, with every request answered by `answer`. */
function pageOf (answer) {
  return Object.assign(view.data(), methods, {
    $t: key => key,
    $message: vi.fn(),
    $http: httpOf(vi.fn(() => Promise.resolve(answer || { data: { code: 0 } })))
  })
}

describe('access control: switching between the blacklist and the whitelist', () => {
  // Regression: both modes shared the one input, and a switch left its text as it was — the
  // blacklist was then saved as the whitelist (or the other way round)
  it('clears the list that was typed for the other mode, and says why', () => {
    const page = pageOf()
    page.mode = 'WHITE'
    page.addresses = '10.0.0.1\n10.0.0.2'

    methods.handleModeChange.call(page)

    expect(page.addresses).toBe('')
    expect(page.$message).toHaveBeenCalledWith('setting.modeSwitchCleared')
  })

  it('so the list of the mode before is never saved under the mode chosen now', async () => {
    const page = pageOf()
    Object.assign(page, { status: 'ON', mode: 'BLACK', addresses: '10.0.0.1' })

    // the user switches to the whitelist and saves without typing anything
    page.mode = 'WHITE'
    methods.handleModeChange.call(page)
    methods.handleSave.call(page)
    await flush()

    // nothing typed for the new mode: nothing is posted, and the page says the list is empty
    expect(page.$http).not.toHaveBeenCalled()
    expect(window.alert).toHaveBeenLastCalledWith('setting.ipListEmpty')
  })

  it('a switch with nothing to clear explains the two lists all the same', () => {
    const page = pageOf()
    page.mode = 'BLACK'
    page.addresses = ''

    methods.handleModeChange.call(page)

    expect(page.addresses).toBe('')
    expect(page.$message).toHaveBeenCalledWith('setting.modeSwitchCleared')
  })

  // Only the user's click switches modes: loading the stored configuration sets them too, and
  // must not wipe the list it just read
  it('loading the stored configuration is not a switch: its list stays', async () => {
    const page = pageOf({ data: { code: 0, data: { status: 'ON', mode: 'WHITE', addresses: '10.0.0.9' } } })

    methods.loadData.call(page)
    await flush()

    expect(page.mode).toBe('WHITE')
    expect(page.addresses).toBe('10.0.0.9')
    expect(page.$message).not.toHaveBeenCalled()
  })

  it('the radios ask the page on every change, and the wording exists in both languages', () => {
    expect(source).toMatch(/<el-radio-group v-model="mode"\s+@change="handleModeChange">/)
    expect(zh.setting.modeSwitchCleared).toContain('黑名单与白名单')
    expect(zh.setting.modeSwitchCleared).toContain('已清空')
    expect(en.setting.modeSwitchCleared).toContain('separately')
    expect(en.setting.modeSwitchCleared).toContain('cleared')
  })
})
