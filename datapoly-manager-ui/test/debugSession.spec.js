// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { TERMINAL_STATES, isTerminal, traceRows, logEntries, mergeEvents, paramsText, POLL_INTERVAL_MS } from '../src/utils/debugSession'

const ev = (seq, kind, extra) => Object.assign({ seq, kind, at: 1000 + seq }, extra || {})

describe('debugSession: reading the trace', () => {
  it('folds consecutive steps on the same line into one row with a count', () => {
    const rows = traceRows([
      ev(1, 'start'), ev(2, 'step', { line: 1 }), ev(3, 'step', { line: 2 }), ev(4, 'step', { line: 2 }),
      ev(5, 'step', { line: 2 }), ev(6, 'step', { line: 3 }), ev(7, 'step', { line: 2 }), ev(8, 'done', { stopped: false, elapsedMs: 3 })
    ])
    expect(rows.map(r => [r.line, r.count])).toEqual([[1, 1], [2, 3], [3, 1], [2, 1]])
    expect(rows[1].seq).toBe(3)
    expect(rows[1].lastSeq).toBe(5)
    // start and done are not rows; the rows are keyed by the first step's seq
    expect(rows.map(r => r.key)).toEqual(['s2', 's3', 's6', 's7'])
  })

  it('lists the sql, print, log and error events under the step they followed', () => {
    const rows = traceRows([
      ev(1, 'start'), ev(2, 'step', { line: 4 }), ev(3, 'sql', { text: 'select 1', params: [1], costs: 7 }),
      ev(4, 'print', { text: 'hello' }), ev(5, 'step', { line: 5 }), ev(6, 'log', { level: 'WARN', text: 'careful' }),
      ev(7, 'step', { line: 6 }), ev(8, 'error', { line: 6, message: 'boom' }), ev(9, 'done')
    ])
    expect(rows[0].did.map(d => d.kind)).toEqual(['sql', 'print'])
    expect(rows[1].did.map(d => d.kind)).toEqual(['log'])
    expect(rows[2].did.map(d => d.kind)).toEqual(['error'])
    expect(rows[0].did[0].costs).toBe(7)
    // events before the first step still show: a row of their own at line 0
    const early = traceRows([ev(1, 'sql', { text: 'select 2' }), ev(2, 'step', { line: 1 })])
    expect(early[0].line).toBe(0)
    expect(early[0].did.length).toBe(1)
  })

  it('knows the terminal states and the polling interval', () => {
    expect(TERMINAL_STATES).toEqual(['DONE', 'STOPPED', 'FAILED'])
    expect(isTerminal('DONE')).toBe(true)
    expect(isTerminal('STOPPED')).toBe(true)
    expect(isTerminal('FAILED')).toBe(true)
    expect(isTerminal('RUNNING')).toBe(false)
    expect(isTerminal(null)).toBe(false)
    expect(POLL_INTERVAL_MS).toBe(500)
  })

  it('builds the log entries with the sql cost and params, and filters them', () => {
    const entries = logEntries([
      ev(1, 'sql', { text: 'select 1', params: [1, 'a'], costs: 7 }),
      ev(2, 'print', { text: 'hello' }),
      ev(3, 'log', { level: 'WARN', text: 'careful' }),
      ev(4, 'error', { line: 9, message: 'boom' }),
      ev(5, 'step', { line: 3 }),
      ev(6, 'start'), ev(7, 'done')
    ])
    expect(entries.map(e => e.kind)).toEqual(['sql', 'print', 'log', 'error'])
    expect(entries[0].params).toEqual([1, 'a'])
    expect(entries[0].costs).toBe(7)
    expect(entries[3].text).toBe('boom')
    expect(logEntries([{ seq: 1, kind: 'sql' }, { seq: 2, kind: 'print' }], 'sql').map(e => e.kind)).toEqual(['sql'])
    expect(logEntries([], 'sql')).toEqual([])
    expect(paramsText([1, null, 'a'])).toBe('1, null, a')
    expect(paramsText(null)).toBe('')
  })

  it('merges a page of events by seq and keeps the cursor at what the server handed out', () => {
    const held = [ev(1, 'start'), ev(2, 'step', { line: 1 })]
    const first = mergeEvents(held, { state: 'RUNNING', seq: 4, truncated: false, events: [ev(3, 'step', { line: 2 }), ev(4, 'sql', { text: 'x' })] })
    expect(first.events.map(e => e.seq)).toEqual([1, 2, 3, 4])
    expect(first.seq).toBe(4)
    expect(first.state).toBe('RUNNING')
    expect(first.truncated).toBe(false)
    // a page that repeats an event (the cursor lagged) adds nothing twice
    const again = mergeEvents(first.events, { state: 'RUNNING', seq: 5, truncated: true, events: [ev(4, 'sql', { text: 'x' }), ev(5, 'step', { line: 3 })] })
    expect(again.events.map(e => e.seq)).toEqual([1, 2, 3, 4, 5])
    expect(again.truncated).toBe(true)
    // no new events: the cursor still follows the server, so the next poll asks after what exists
    const idle = mergeEvents(again.events, { state: 'DONE', seq: 7, events: [] })
    expect(idle.seq).toBe(7)
    expect(idle.state).toBe('DONE')
    // nothing held, a broken answer: empty
    expect(mergeEvents([], null).events).toEqual([])
    expect(mergeEvents(undefined, { events: 'nope' }).events).toEqual([])
  })
})
