// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'

describe('setting client: authentication algorithm against expiry', () => {
  const view = loadViewOptions('../../src/views/setting/client.vue')
  const TOKEN = { type: 'token', name: 'Token', description: '', defaultType: true }
  const HMAC = { type: 'hmac-sha256', name: 'HMAC-SHA256', description: 'sign the body', defaultType: false }
  const FALLBACK = [{ type: 'token', name: 'Token', description: '', defaultType: true }]
  const context = (authTypes, authType, expireTime) => ({
    authTypes,
    createform: { authType, expireTime },
    // the page reads its computed off `this`, which a plain context does not have
    get isBuiltInAuth () { return view.computed.isBuiltInAuth.call(this) },
    $t: key => key
  })

  it('offers one-shot expiry for the built-in algorithm only', () => {
    // one-shot means "the single token is consumed by the first request"; another algorithm has no
    // such token, and the server rejects the combination
    expect(view.computed.isBuiltInAuth.call(context([TOKEN, HMAC], 'token'))).toBe(true)
    expect(view.computed.isBuiltInAuth.call(context([TOKEN, HMAC], 'hmac-sha256'))).toBe(false)
  })

  it('drops a chosen one-shot expiry when the admin switches to another algorithm', () => {
    const ctx = context([TOKEN, HMAC], 'hmac-sha256', 'EXPIRE_ONLY_ONCE')

    view.methods.onAuthTypeChange.call(ctx)

    expect(ctx.createform.expireTime).toBe('')
  })

  it('leaves every other expiry choice alone', () => {
    const timed = context([TOKEN, HMAC], 'hmac-sha256', 'EXPIRE_01_DAY')
    view.methods.onAuthTypeChange.call(timed)
    expect(timed.createform.expireTime).toBe('EXPIRE_01_DAY')

    const oneShot = context([TOKEN, HMAC], 'token', 'EXPIRE_ONLY_ONCE')
    view.methods.onAuthTypeChange.call(oneShot)
    expect(oneShot.createform.expireTime).toBe('EXPIRE_ONLY_ONCE')
  })

  it('defaults a new client to the built-in algorithm, wherever it sits in the list', () => {
    const loaded = { authTypes: [HMAC, TOKEN] }
    expect(view.methods.defaultAuthType.call(loaded)).toBe('token')
    // the page opens before the list has arrived: the built-in placeholder still names a type
    expect(view.methods.defaultAuthType.call({ authTypes: FALLBACK })).toBe('token')
  })

  it('keeps the placeholder list when the registry cannot be read', async () => {
    const failed = { authTypes: FALLBACK, $http: { get: vi.fn(() => Promise.resolve({ data: { code: 500 } })) } }

    await view.methods.loadAuthTypes.call(failed)

    expect(failed.authTypes).toEqual(FALLBACK)

    const rejected = { authTypes: FALLBACK, $http: { get: vi.fn(() => Promise.reject(new Error('down'))) } }
    await view.methods.loadAuthTypes.call(rejected)
    expect(rejected.authTypes).toEqual(FALLBACK)
  })

  it('takes the registry list once it arrives', async () => {
    const ctx = { authTypes: FALLBACK, $http: { get: vi.fn(() => Promise.resolve({ data: { code: 0, data: [TOKEN, HMAC] } })) } }

    await view.methods.loadAuthTypes.call(ctx)

    expect(ctx.authTypes).toEqual([TOKEN, HMAC])
  })
})
