// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
/**
 * A CodeMirror 6 completion source over the flat /completions catalog ({ meta, caption, value, score }):
 * syntax snippets and `module.method( )` templates. The prefix is the dotted word before the cursor, so
 * `db.` proposes the db module's methods only (the Ace editor split the prefix without the dot and
 * proposed nothing after one); `db.sel` narrows further, by a fuzzy match on the rest. Applying an
 * option replaces the whole dotted prefix with its value.
 */
const DOTTED_PREFIX = /(?:[\w$]+\.)+[\w$]*$|(?:[\w$]+)$/

/** The dotted word before the cursor: 'db.sel' in 'return db.sel|', '' after a space. */
export function dottedPrefixBefore (text) {
  const match = DOTTED_PREFIX.exec(text)
  return match ? match[0] : ''
}

/** How well a candidate matches the typed text: 3 prefix, 2 word start, 1 subsequence, 0 no match. */
export function matchScore (candidate, typed) {
  const text = (candidate || '').toLowerCase()
  const lower = typed.toLowerCase()
  if (!lower) {
    // nothing typed after the dot yet: every member of it is a candidate
    return text ? 1 : 0
  }
  if (text.startsWith(lower)) {
    return 3
  }
  if (text.split(/[^a-z0-9]+/i).some(word => word.toLowerCase().startsWith(lower))) {
    return 2
  }
  let at = 0
  for (const char of lower) {
    at = text.indexOf(char, at)
    if (at < 0) {
      return 0
    }
    at++
  }
  return 1
}

export function buildGroovyCompletionSource (readCatalog) {
  return context => {
    const before = context.state.doc.sliceString(Math.max(0, context.pos - 200), context.pos)
    const prefix = dottedPrefixBefore(before)
    if (!prefix) {
      return null
    }
    const lastDot = prefix.lastIndexOf('.')
    const member = lastDot < 0 ? '' : prefix.slice(0, lastDot + 1)
    const typed = prefix.slice(lastDot + 1)
    const options = []
    for (const hint of readCatalog() || []) {
      const value = hint.value || ''
      // a member prefix narrows to that module: 'db.' proposes db.* only
      if (member && !value.startsWith(member)) {
        continue
      }
      const score = matchScore(value.slice(member.length), typed)
      if (!score) {
        continue
      }
      options.push({
        label: hint.caption || value,
        detail: hint.meta,
        apply: value,
        // a module method template ends in its empty parentheses ("db.selectAll( )"); the rest are snippets
        type: /\( \)$/.test(value) ? 'method' : 'keyword',
        boost: (hint.score || 1) * score
      })
    }
    return options.length ? { from: context.pos - prefix.length, options } : null
  }
}
