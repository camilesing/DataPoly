// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, beforeEach } from 'vitest'
import * as authStorage from '../src/utils/authStorage.js'
import { loadViewOptions } from './helpers/sfcScript'

const view = loadViewOptions('../../src/components/userDropdown/index.vue', {
  '../../utils/authStorage': authStorage
})

// The header as it is created, the component’s hooks operating on it. Methods are bound to
// it the way Vue binds them, since a listener registered as `this.syncVersion` relies on that.
function header () {
  const ctx = Object.assign({}, view.data())
  Object.keys(view.methods).forEach(name => { ctx[name] = view.methods[name].bind(ctx) })
  view.created.call(ctx)
  return ctx
}

describe('userDropdown: the version shown in the header', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('reads what is stored when the header is created', () => {
    authStorage.setAuth('version', '1.11.0')
    expect(header().version).toBe('1.11.0')
  })

  // Regression: login now navigates first and fetches the version afterwards
  // (views/login/index.vue), i.e. usually after this header mounted — the number has to
  // arrive at the header that is already on screen
  it('picks up a version stored after the header mounted', () => {
    const ctx = header()
    expect(ctx.version).toBeNull()
    view.mounted.call(ctx)
    authStorage.setAuth('version', '1.11.0')
    expect(ctx.version).toBe('1.11.0')
  })

  it('stops listening once the header is gone, and ignores every other key', () => {
    const ctx = header()
    view.mounted.call(ctx)
    authStorage.setAuth('version', '1.11.0')
    authStorage.setAuth('username', 'bob')
    expect(ctx.version).toBe('1.11.0')
    view.beforeDestroy.call(ctx)
    authStorage.setAuth('version', '1.12.0')
    expect(ctx.version).toBe('1.11.0')
  })
})
