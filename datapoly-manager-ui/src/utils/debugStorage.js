// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
/**
 * What the debug drawer remembers between runs (C3, decision ⑦ B): the last parameter values of an API, and
 * the last ten runs of an API with their parameters, duration, outcome and failing line. localStorage under
 * the `dp.debug.*` prefix — NOT authStorage's keys: this is not login state, a logout does not clear it (the
 * next user of the browser sees the last values an API was debugged with, which are the API's own test
 * inputs; an application token never goes in here). The cURL builder is pure: it renders what a run would be
 * on the gateway, with the application token left as a placeholder.
 */
const PREFIX = 'dp.debug.'
const HISTORY_LIMIT = 10

/** A storage that answers null for everything (no window: a unit test, SSR). */
function storage () {
  try {
    return typeof window !== 'undefined' && window.localStorage ? window.localStorage : null
  } catch (e) {
    return null
  }
}

function read (key, fallback) {
  const store = storage()
  if (!store) {
    return fallback
  }
  try {
    const raw = store.getItem(PREFIX + key)
    return null === raw ? fallback : JSON.parse(raw)
  } catch (e) {
    return fallback
  }
}

function write (key, value) {
  const store = storage()
  if (!store) {
    return
  }
  try {
    store.setItem(PREFIX + key, JSON.stringify(value))
  } catch (e) {
    // a full or disabled storage: the drawer works, it just does not remember
  }
}

/**
 * The values of the last debug run of an API: { paramName: value | [values] }, read from the drawer's
 * rows (value / arrayValues). An API never debugged answers {}.
 */
export function lastParams (apiId) {
  const saved = read('params.' + apiId, null)
  return saved && typeof saved === 'object' ? saved : {}
}

/** Remembers the values the drawer is about to run with. */
export function saveParams (apiId, rows) {
  const values = {}
  for (const row of rows || []) {
    if (!row || !row.name) {
      continue
    }
    values[row.name] = row.isArray ? (row.arrayValues || []).filter(v => v !== '' && v !== null && v !== undefined) : (row.value === '' ? null : row.value)
  }
  write('params.' + apiId, values)
}

/** The last runs of an API, newest first: { at, elapsedMs, ok, errorLine, params }. */
export function history (apiId) {
  const saved = read('history.' + apiId, [])
  return Array.isArray(saved) ? saved : []
}

/** Adds a run to the API's history and keeps the newest ten. */
export function addHistory (apiId, entry) {
  const list = history(apiId)
  list.unshift(Object.assign({}, entry, { at: entry.at || Date.now() }))
  const kept = list.slice(0, HISTORY_LIMIT)
  write('history.' + apiId, kept)
  return kept
}

/** Whether a stored value can go back into a drawer row: the shapes the drawer edits. */
function restoreInto (row, value) {
  if (row.isArray) {
    row.arrayValues = Array.isArray(value) ? value.slice() : (value === null || value === undefined ? [] : [value])
    return
  }
  row.value = value === undefined ? null : value
}

/**
 * Fills the drawer's rows from the remembered values: a row whose name was remembered gets its value back,
 * a row that was not keeps what it has. Answers the rows (the same objects, filled).
 */
export function applyLastParams (apiId, rows) {
  const saved = lastParams(apiId)
  for (const row of rows || []) {
    if (row && row.name && Object.prototype.hasOwnProperty.call(saved, row.name)) {
      restoreInto(row, saved[row.name])
    }
  }
  return rows
}

/**
 * The cURL of a run through the gateway: the method, the full address (prefix + path), the JSON body of
 * the declared parameters, and the headers a caller needs — the content type, and the application token
 * as a placeholder (`<APP_TOKEN>`): the real token is a secret and never leaves the manager's token page.
 * `params`: [{ name, isArray, value, arrayValues }] — the drawer's rows; null values are left out.
 */
export function buildCurl ({ prefix, path, method, params, contentType }) {
  const address = (prefix || '') + (path || '')
  const body = {}
  for (const row of params || []) {
    if (!row || !row.name) {
      continue
    }
    if (row.isArray) {
      const values = (row.arrayValues || []).filter(v => v !== '' && v !== null && v !== undefined)
      if (values.length) {
        body[row.name] = values
      }
    } else if (row.value !== '' && row.value !== null && row.value !== undefined) {
      body[row.name] = row.value
    }
  }
  const type = contentType || 'application/json'
  const lines = ["curl -X " + (method || 'GET') + " '" + address + "'"]
  lines.push("  -H 'Content-Type: " + type + "'")
  lines.push("  -H 'Authorization: <APP_TOKEN>'")
  if (Object.keys(body).length) {
    lines.push('  -d ' + shellQuote(JSON.stringify(body)))
  }
  return lines.join(' \\\n')
}

/** Single-quotes a string for a POSIX shell: the one quoting every char survives. */
function shellQuote (text) {
  return "'" + String(text).split("'").join("'\\''") + "'"
}

/** Forgets everything of an API, or (no id) of all; for a test and a "clear" button. */
export function forgetDebug (apiId) {
  const store = storage()
  if (!store) {
    return
  }
  const keys = []
  for (let i = 0; i < store.length; i++) {
    const key = store.key(i)
    if (key && key.startsWith(PREFIX) && (!apiId || key.endsWith('.' + apiId))) {
      keys.push(key)
    }
  }
  keys.forEach(key => store.removeItem(key))
}

export const DEBUG_HISTORY_LIMIT = HISTORY_LIMIT
