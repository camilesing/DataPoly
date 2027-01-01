// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { toSqlNamespace } from '../src/utils/sqlNamespace'

describe('toSqlNamespace: tableHints → @codemirror/lang-sql schema', () => {
  it('keeps a plain table with its columns and hands back a copy', () => {
    const hints = { t_user: ['id', 'name'] }
    const schema = toSqlNamespace(hints)
    expect(schema).toEqual({ t_user: ['id', 'name'] })
    expect(schema.t_user).not.toBe(hints.t_user)
    schema.t_user.push('extra')
    expect(hints.t_user).toEqual(['id', 'name'])
  })

  it('nests a dotted table name as a namespace, so "shop." proposes its tables', () => {
    expect(toSqlNamespace({ 'shop.orders': ['id'], 'shop.items': ['sku'] })).toEqual({
      shop: { orders: ['id'], items: ['sku'] }
    })
    expect(toSqlNamespace({ 'a.b.c': ['x'] })).toEqual({ a: { b: { c: ['x'] } } })
  })

  it('answers an empty schema for nothing', () => {
    expect(toSqlNamespace({})).toEqual({})
    expect(toSqlNamespace(null)).toEqual({})
    expect(toSqlNamespace({ t: 'not a list' })).toEqual({ t: [] })
  })
})
