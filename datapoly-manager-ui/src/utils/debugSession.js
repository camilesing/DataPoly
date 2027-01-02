// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
/**
 * The debug session the drawer polls (B2/B3): the pure functions over the event stream — how the trace is
 * aggregated for the Trace tab, how the log is built from the same events, when polling stops. The polling
 * itself lives in the page (it needs $http and the drawer's lifecycle); everything here is testable alone.
 */

/** The states a session ends in; the page stops polling once the state is one of them. */
export const TERMINAL_STATES = ['DONE', 'STOPPED', 'FAILED']

export function isTerminal (state) {
  return TERMINAL_STATES.indexOf(state) >= 0
}

/**
 * The Trace tab's rows: the step events in order, consecutive steps on the same line folded into one row
 * with a count — a loop's iterations read as "line 12 ×40" instead of forty rows. Each row keeps the seq of
 * its first step (the key) and of its last one, so a click can still find the event, and the SQL and print
 * events that ran after the step's line are listed under it (what the step did), with their seq as keys.
 */
export function traceRows (events) {
  const rows = []
  for (const event of events || []) {
    if (!event || event.kind === 'start' || event.kind === 'done') {
      continue
    }
    const last = rows[rows.length - 1]
    if (event.kind === 'step') {
      if (last && last.line === event.line) {
        last.count += 1
        last.lastSeq = event.seq
        last.lastAt = event.at
      } else {
        rows.push({ key: 's' + event.seq, seq: event.seq, lastSeq: event.seq, line: event.line, count: 1, at: event.at, lastAt: event.at, did: [] })
      }
      continue
    }
    // sql / print / log / error: what the latest step did; before any step, a row of their own
    const row = last || { key: 's0', seq: 0, lastSeq: 0, line: 0, count: 0, at: event.at, lastAt: event.at, did: [] }
    row.did.push(event)
    if (!last) {
      rows.push(row)
    }
  }
  return rows
}

/** The log tab's entries from the same events: sql with cost and params, print and log with their text. */
export function logEntries (events, filter) {
  const entries = []
  for (const event of events || []) {
    if (!event || !event.kind) {
      continue
    }
    if (event.kind === 'sql') {
      entries.push({ key: 'e' + event.seq, seq: event.seq, kind: 'sql', text: event.text, params: event.params, costs: event.costs, line: event.line })
    } else if (event.kind === 'print') {
      entries.push({ key: 'e' + event.seq, seq: event.seq, kind: 'print', text: event.text })
    } else if (event.kind === 'log') {
      entries.push({ key: 'e' + event.seq, seq: event.seq, kind: 'log', level: event.level, text: event.text })
    } else if (event.kind === 'error') {
      entries.push({ key: 'e' + event.seq, seq: event.seq, kind: 'error', text: event.message, line: event.line })
    }
  }
  if (!filter || filter === 'all') {
    return entries
  }
  return entries.filter(entry => entry.kind === filter)
}

/** The SQL parameters as the panel renders them: a list, or nothing. */
export function paramsText (params) {
  if (!params) {
    return ''
  }
  if (Array.isArray(params)) {
    return params.map(p => (p === null || p === undefined ? 'null' : String(p))).join(', ')
  }
  return String(params)
}

/**
 * Reads a page of events: merges what came back into what the page holds (deduplicated by seq, in seq order)
 * and answers the new cursor and the server's flags. A truncated answer sets the flag once — the oldest
 * events were overwritten before they were read, and the page says so at the top of the Trace tab.
 */
export function mergeEvents (held, answer) {
  const incoming = (answer && Array.isArray(answer.events)) ? answer.events : []
  const bySeq = new Map()
  for (const event of held || []) {
    bySeq.set(event.seq, event)
  }
  for (const event of incoming) {
    bySeq.set(event.seq, event)
  }
  const merged = Array.from(bySeq.values()).sort((a, b) => a.seq - b.seq)
  const last = incoming.length ? incoming[incoming.length - 1].seq : 0
  const serverSeq = answer && typeof answer.seq === 'number' ? answer.seq : last
  return {
    events: merged,
    // the cursor: what the server says it handed out last, so a page that saw no new event still moves
    seq: Math.max(serverSeq, last),
    state: (answer && answer.state) || null,
    truncated: !!(answer && answer.truncated)
  }
}

/** The polling interval (decision ⑤): half a second. */
export const POLL_INTERVAL_MS = 500

const SESSION_BASE = '/datapoly/manager/api/v1/assignment/debug/session/'

/** The trace's event stream (round 3, C3): the ticket in the query (an EventSource carries no headers), the events after a seq. */
export function streamUrl (sessionId, ticket, after) {
  return SESSION_BASE + encodeURIComponent(sessionId) + '/events/stream?ticket=' + encodeURIComponent(ticket) +
    '&after=' + (after || 0)
}

/** The event kinds the stream names; each arrives as the event's JSON. */
export const STREAM_EVENT_KINDS = ['start', 'step', 'sql', 'print', 'log', 'error', 'done']

/**
 * One EventSource over a session's trace: every event to onEvent as it comes, the terminal state to onState,
 * any failure to onError — the caller closes the source and decides (a fresh ticket, or the poll). The
 * browser resumes with Last-Event-ID on its own reconnects; a ticket is spent on first use, so the caller's
 * reopen passes the last seq as after.
 */
export function openStream (sessionId, ticket, after, handlers) {
  const source = new EventSource(streamUrl(sessionId, ticket, after))
  for (const kind of STREAM_EVENT_KINDS) {
    source.addEventListener(kind, message => handlers.onEvent(JSON.parse(message.data)))
  }
  source.addEventListener('state', message => handlers.onState(JSON.parse(message.data).state))
  source.onerror = () => handlers.onError()
  return source
}
