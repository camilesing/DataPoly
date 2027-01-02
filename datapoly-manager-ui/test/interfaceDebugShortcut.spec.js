// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'
import * as debugSession from '../src/utils/debugSession'
import * as debugStorage from '../src/utils/debugStorage'

const source = readFileSync(new NodeURL('../src/views/interface/common.vue', import.meta.url), 'utf8')
const common = loadViewOptions('../../src/views/interface/common.vue', {
  '../../utils/debugSession.js': debugSession,
  '../../utils/debugStorage.js': debugStorage
})

describe('the debug drawer: the shortcut (C4)', () => {
  it('listens for Cmd/Ctrl-Enter while it lives, and stops listening when it goes', () => {
    expect(source).toMatch(/document\.addEventListener\('keydown', this\.handleDebugShortcut\)/)
    expect(source).toMatch(/document\.removeEventListener\('keydown', this\.handleDebugShortcut\)/)
  })

  it('runs the debug on Cmd/Ctrl-Enter only while the drawer is open', () => {
    const page = Object.assign({}, common.data.call({ $t: key => key }), common.methods, { showDebugDrawer: false })
    page.handleExecuteDebug = vi.fn()
    const key = init => ({ key: 'Enter', preventDefault: vi.fn(), ...init })
    // closed: nothing, whatever the keys
    page.handleDebugShortcut(key({ metaKey: true }))
    page.handleDebugShortcut(key({ ctrlKey: true }))
    expect(page.handleExecuteDebug).not.toHaveBeenCalled()
    // open: Cmd-Enter on a Mac, Ctrl-Enter elsewhere
    page.showDebugDrawer = true
    page.handleDebugShortcut(key({ metaKey: true }))
    page.handleDebugShortcut(key({ ctrlKey: true }))
    expect(page.handleExecuteDebug).toHaveBeenCalledTimes(2)
    // Shift- or Alt-Enter, a plain Enter, another key: not the shortcut
    page.handleDebugShortcut(key({ metaKey: true, shiftKey: true }))
    page.handleDebugShortcut(key({ metaKey: true, altKey: true }))
    page.handleDebugShortcut(key({}))
    page.handleDebugShortcut({ key: 's', metaKey: true, preventDefault: vi.fn() })
    expect(page.handleExecuteDebug).toHaveBeenCalledTimes(2)
    // the handled key does not insert a newline anywhere
    const handled = key({ metaKey: true })
    page.handleDebugShortcut(handled)
    expect(handled.preventDefault).toHaveBeenCalledTimes(1)
  })
})
