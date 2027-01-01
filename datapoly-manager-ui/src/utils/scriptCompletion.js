// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
/**
 * A CodeMirror 6 completion source over the script editor's /completions catalog. The catalog is
 * { items, modules, snippets }: the flat list the editor has always read (syntax snippets and
 * `module.method( )` templates) and the same as structured modules. With the modules, `db.` proposes
 * the db module's methods — detail the return type, info the signature and the documentation, a method
 * applied with the cursor inside its parentheses — and a bare word proposes module names first. Without
 * them (an older answer, a plain array) the flat list is filtered the way it always was.
 */
const DOTTED_PREFIX = /(?:[\w$]+\.)+[\w$]*$|(?:[\w$]+)$/

// the methods a script reaches for most; they sort ahead of the rest of their module
const COMMON_METHODS = ['selectAll', 'selectOne', 'selectCount', 'page', 'update', 'insert', 'delete', 'get', 'connect', 'execute', 'commit', 'rollback']

/** The catalog as the source reads it: an older plain array is the flat list alone. */
export function normalizeCatalog (catalog) {
  if (Array.isArray(catalog)) {
    return { items: catalog, modules: [], snippets: [] }
  }
  return {
    items: (catalog && catalog.items) || [],
    modules: (catalog && catalog.modules) || [],
    snippets: (catalog && catalog.snippets) || []
  }
}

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
  // a word start: after a separator, or at a camelCase boundary (the All of selectAll)
  const words = (candidate || '').split(/[^A-Za-z0-9$]+|(?<=[a-z0-9])(?=[A-Z])/)
  if (words.some(word => word.toLowerCase().startsWith(lower))) {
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

/** `db.selectAll(String sqlOrXml) -> List<Map<String, Object>>`: what the tooltip shows first. */
export function methodSignature (module, method) {
  const params = (method.params || []).map(param => (param.type ? param.type + ' ' : '') + param.name).join(', ')
  return module.name + '.' + method.name + '(' + params + ')' + (method.returns ? ' -> ' + method.returns : '')
}

function methodOption (module, method, typed) {
  const score = matchScore(method.name, typed)
  if (!score) {
    return null
  }
  return {
    label: method.name,
    detail: method.returns,
    type: 'method',
    info: methodSignature(module, method) + (method.doc ? '\n\n' + method.doc : ''),
    boost: (COMMON_METHODS.indexOf(method.name) >= 0 ? 4 : 1) * score,
    // the method with empty parentheses, the cursor inside them
    apply: (view, completion, from, to) => {
      view.dispatch({
        changes: { from, to, insert: method.name + '()' },
        selection: { anchor: from + method.name.length + 1 },
        scrollIntoView: true
      })
    }
  }
}

function moduleInfo (module) {
  return (module.methods || []).map(method => methodSignature(module, method)).join('\n')
}

export function buildGroovyCompletionSource (readCatalog) {
  return context => {
    const catalog = normalizeCatalog(readCatalog())
    const before = context.state.doc.sliceString(Math.max(0, context.pos - 200), context.pos)
    const prefix = dottedPrefixBefore(before)
    if (!prefix) {
      return null
    }
    const lastDot = prefix.lastIndexOf('.')
    const member = lastDot < 0 ? '' : prefix.slice(0, lastDot)
    const typed = prefix.slice(lastDot + 1)

    if (member && catalog.modules.length) {
      // the structured half: only the module's own methods, or nothing for a name that is no module
      const module = catalog.modules.find(item => item.name === member)
      if (!module) {
        return null
      }
      const options = (module.methods || [])
        .map(method => methodOption(module, method, typed))
        .filter(Boolean)
        .sort((a, b) => b.boost - a.boost)
      // only what follows the dot is replaced: the module name stays
      return options.length ? { from: context.pos - typed.length, options } : null
    }

    // no structured modules, or no module of that name: the flat list
    const options = []
    for (const item of catalog.modules) {
      const score = matchScore(item.name, typed)
      if (score) {
        options.push({
          label: item.name,
          detail: 'module',
          type: 'module',
          info: moduleInfo(item),
          apply: item.name,
          boost: 5 * score
        })
      }
    }
    for (const hint of catalog.items) {
      const value = hint.value || ''
      // a member prefix narrows to that module: 'db.' proposes db.* only
      if (member && !value.startsWith(member + '.')) {
        continue
      }
      const score = matchScore(value.slice(member ? member.length + 1 : 0), typed)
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
