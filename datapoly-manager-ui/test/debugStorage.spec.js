// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, beforeEach } from 'vitest'
import { lastParams, saveParams, history, addHistory, applyLastParams, buildCurl, forgetDebug, DEBUG_HISTORY_LIMIT } from '../src/utils/debugStorage'

const rows = () => [
  { name: 'id', isArray: false, value: null },
  { name: 'tags', isArray: true, arrayValues: [] },
  { name: 'note', isArray: false, value: null }
]

// the cURL's line continuation: a backslash and a newline
const CONT = ' ' + String.raw`\
`

describe('debugStorage: what the drawer remembers', () => {
  beforeEach(() => forgetDebug())

  it('remembers the last values of an API by name and fills them back into fresh rows', () => {
    expect(lastParams(7)).toEqual({})
    saveParams(7, [
      { name: 'id', isArray: false, value: 42 },
      { name: 'tags', isArray: true, arrayValues: ['a', 'b', ''] },
      { name: 'note', isArray: false, value: '' }
    ])
    expect(lastParams(7)).toEqual({ id: 42, tags: ['a', 'b'], note: null })
    // an API's values are its own
    expect(lastParams(8)).toEqual({})
    const fresh = rows()
    applyLastParams(7, fresh)
    expect(fresh[0].value).toBe(42)
    expect(fresh[1].arrayValues).toEqual(['a', 'b'])
    expect(fresh[2].value).toBeNull()
    // a row the API did not have last time keeps what it has
    const withNew = rows()
    withNew.push({ name: 'extra', isArray: false, value: 'keep me' })
    applyLastParams(7, withNew)
    expect(withNew[3].value).toBe('keep me')
    // a remembered single value fills an array row as one value
    saveParams(9, [{ name: 'one', isArray: false, value: 'x' }])
    expect(applyLastParams(9, [{ name: 'one', isArray: true, arrayValues: [] }])[0].arrayValues).toEqual(['x'])
  })

  it('keeps the newest ten runs of an API, newest first, with the outcome and the failing line', () => {
    expect(history(7)).toEqual([])
    for (let i = 1; i <= 12; i++) {
      addHistory(7, { elapsedMs: i, ok: i !== 3, errorLine: i === 3 ? 12 : 0, params: { id: i }, at: 1000 + i })
    }
    const list = history(7)
    expect(list.length).toBe(DEBUG_HISTORY_LIMIT)
    expect(list[0].at).toBe(1012)
    expect(list[0].params).toEqual({ id: 12 })
    expect(list.find(e => e.at === 1003)).toEqual({ elapsedMs: 3, ok: false, errorLine: 12, params: { id: 3 }, at: 1003 })
    expect(list.some(e => e.at === 1001)).toBe(false)
    // another API's history is untouched, and an entry without a time gets one
    addHistory(8, { elapsedMs: 1, ok: true })
    expect(history(8)[0].at).toBeGreaterThan(0)
    expect(history(7).length).toBe(DEBUG_HISTORY_LIMIT)
  })

  it('forgets one API or everything under its own prefix alone', () => {
    saveParams(7, [{ name: 'id', value: 1 }])
    addHistory(7, { elapsedMs: 1, ok: true })
    saveParams(8, [{ name: 'id', value: 2 }])
    window.localStorage.setItem('token', 'a login token')
    forgetDebug(7)
    expect(lastParams(7)).toEqual({})
    expect(history(7)).toEqual([])
    expect(lastParams(8)).toEqual({ id: 2 })
    expect(window.localStorage.getItem('token')).toBe('a login token')
    forgetDebug()
    expect(lastParams(8)).toEqual({})
    expect(window.localStorage.getItem('token')).toBe('a login token')
  })

  it('builds the cURL of a run: the gateway address, the headers, the JSON body, the token as a placeholder', () => {
    const curl = buildCurl({
      prefix: '/gateway', path: '/order/detail', method: 'POST', contentType: 'application/json',
      params: [
        { name: 'id', isArray: false, value: 1 },
        { name: 'tags', isArray: true, arrayValues: ['a', 'b', ''] },
        { name: 'n', isArray: false, value: '' },
        { name: 'n2', isArray: false, value: null }
      ]
    })
    const expected = [
      "curl -X POST '/gateway/order/detail'",
      "  -H 'Content-Type: application/json'",
      "  -H 'Authorization: <APP_TOKEN>'",
      '  -d ' + "'{" + '"id":1,"tags":["a","b"]' + "}'"
    ].join(CONT)
    expect(curl).toBe(expected)
    // no parameters: no body; GET by default
    expect(buildCurl({ prefix: '', path: '/x', method: 'GET', params: [] })).toBe([
      "curl -X GET '/x'",
      "  -H 'Content-Type: application/json'",
      "  -H 'Authorization: <APP_TOKEN>'"
    ].join(CONT))
    // the content type as given
    expect(buildCurl({ prefix: '/p', path: '/y', method: 'PUT', params: [], contentType: 'text/plain' })).toContain("-H 'Content-Type: text/plain'")
    // a single quote inside a value: the POSIX spelling — close, an escaped quote, open again
    const quoted = buildCurl({ prefix: '', path: '/z', method: 'POST', params: [{ name: 'q', value: "a'b" }] })
    const bodyLine = quoted.split('\n').pop()
    expect(bodyLine).toBe("  -d '{" + '"q":"a' + "'\\''" + 'b"}' + "'")
  })
})
