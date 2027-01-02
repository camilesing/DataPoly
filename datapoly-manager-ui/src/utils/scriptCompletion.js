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

/** Groovy's keywords, as the editor proposes them (distinct from the syntax snippets the catalog carries). */
export const GROOVY_KEYWORDS = ['as', 'assert', 'break', 'case', 'catch', 'class', 'const', 'continue', 'def', 'default', 'do',
  'else', 'enum', 'extends', 'false', 'finally', 'for', 'goto', 'if', 'implements', 'import', 'in', 'instanceof',
  'interface', 'new', 'null', 'package', 'return', 'super', 'switch', 'this', 'throw', 'throws', 'trait', 'true',
  'try', 'while']

/**
 * The local variables a script declares before the cursor (C1): `def name` (one or many), `Type name = …`,
 * `name = …` at the start of a statement (an untyped binding the script creates), `for (x in …)`,
 * `for (Type x : …)`, and closure parameters `{ a, b -> … }`. A name after the cursor does not count. Only
 * names the Groovy lexer would accept; a dotted left side (`a.b = 1`) is a property, not a new variable.
 */
export function localVariables (text) {
  const found = new Set()
  const scan = chunk => {
    // def a, b = 1 / Type name = … / name = … (statement start: after a newline, ; { or the document's start)
    const decl = /(?:^|[\n;{]\s*)(?:def|final\s+def|def\s+final|[A-Z][\w$]*(?:\.[\w$]+)?)\s+([a-z_$][\w$]*(?:\s*,\s*[a-z_$][\w$]*)*)\s*(?==|;|$|\n|\))/g
    let m
    while ((m = decl.exec(chunk)) !== null) {
      for (const name of m[1].split(',')) {
        found.add(name.trim())
      }
    }
    // a bare assignment at a statement start: name = …
    const assign = /(?:^|[\n;{]\s*)([a-z_$][\w$]*)\s*=(?!=)[^=]/g
    while ((m = assign.exec(chunk)) !== null) {
      found.add(m[1])
    }
    // for (x in …) / for (Type x : …) / for (def x : …)
    const loop = /for\s*\(\s*(?:def\s+|[A-Z][\w$]*(?:\.[\w$]+)?\s+)?([a-z_$][\w$]*)\s+(?:in|:)\s/g
    while ((m = loop.exec(chunk)) !== null) {
      found.add(m[1])
    }
    // closure parameters: { a, b -> … } and { Type a -> … }
    const closure = /\{\s*((?:[A-Z][\w$]*\s+)?[a-z_$][\w$]*(?:\s*,\s*(?:[A-Z][\w$]*\s+)?[a-z_$][\w$]*)*)\s*->/g
    while ((m = closure.exec(chunk)) !== null) {
      for (const part of m[1].split(',')) {
        const words = part.trim().split(/\s+/)
        found.add(words[words.length - 1])
      }
    }
  }
  scan(text)
  const list = []
  for (const name of found) {
    if (!GROOVY_KEYWORDS.includes(name) && name !== 'it') {
      list.push(name)
    }
  }
  return list
}

/** The import prefix before the cursor: 'import java.u' or 'import static java.math.B', '' otherwise. */
export function importPrefixBefore (text) {
  const match = /(?:^|\n)\s*import\s+(?:static\s+)?([\w$]*(?:\.[\w$]*)*)$/.exec(text)
  return match ? match[1] : null
}

/** The package an import prefix names and what the user typed of the class: ['java.util', 'Ar'] for 'java.util.Ar'. */
export function splitImportPrefix (prefix) {
  const at = prefix.lastIndexOf('.')
  if (at < 0) {
    return ['', prefix]
  }
  return [prefix.slice(0, at), prefix.slice(at + 1)]
}

/** The class name before a dot: 'Math.' or 'BigDecimal.' (a capitalized receiver), '' otherwise. */
export function classNameBefore (text) {
  // a capitalized receiver, possibly qualified (java.math.BigDecimal.value): the last capitalized segment is the class
  const match = /\b([A-Z][\w$]*(?:\.[\w$]+)*)\.([\w$]*)$/.exec(text)
  return match ? { name: match[1], typed: match[2] } : null
}

/** The #{} parameter reference before the cursor inside a string: 'select * from t where id = #{id' -> 'id'. */
export function paramRefBefore (text) {
  const match = /#\{([\w$]*)$/.exec(text)
  return match && !/[\w$]\}\s*$/.test(text.slice(0, text.length - match[0].length)) ? match[1] : null
}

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

/** Wraps an option list as a result replacing the typed word. */
function result (pos, typedLength, options) {
  return options.length ? { from: pos - typedLength, options } : null
}

const CLASS_CACHE = new Map()

/** The classes of an allowed package, or the members of a class, through the manager; cached per name. */
function classLookup (http, kind, key) {
  const cacheKey = kind + ':' + key
  if (CLASS_CACHE.has(cacheKey)) {
    return Promise.resolve(CLASS_CACHE.get(cacheKey))
  }
  const url = kind === 'package'
    ? '/datapoly/manager/api/v1/assignment/script/classes?package=' + encodeURIComponent(key)
    : '/datapoly/manager/api/v1/assignment/script/class?name=' + encodeURIComponent(key)
  return http({ method: 'GET', url }).then(res => {
    const data = res && res.data && 0 === res.data.code ? res.data.data : null
    CLASS_CACHE.set(cacheKey, data)
    return data
  }).catch(() => null)
}

/** Forgets the class lookups (a test, or a changed configuration). */
export function forgetClassLookups () {
  CLASS_CACHE.clear()
}

function memberOption (member, typed) {
  const score = matchScore(member.name, typed)
  if (!score) {
    return null
  }
  return {
    label: member.name,
    detail: member.returnType || (member.kind === 'constructor' ? 'constructor' : member.kind),
    type: member.kind === 'field' || member.kind === 'static field' ? 'property' : (member.kind === 'constructor' ? 'class' : 'function'),
    info: member.signature + (member.staticMember ? ' (static)' : ''),
    boost: score * (member.kind === 'method' || member.kind === 'static method' ? 2 : 1),
    // a constructor or method gets its parentheses, the cursor inside; a field is inserted as it is
    apply: (view, completion, from, to) => {
      const call = member.kind === 'method' || member.kind === 'static method' || member.kind === 'constructor'
      view.dispatch({
        changes: { from, to, insert: member.name + (call ? '()' : '') },
        selection: { anchor: from + member.name.length + (call ? 1 : 0) },
        scrollIntoView: true
      })
    }
  }
}

/**
 * The completion source of the Groovy editor (C1). `options`: `readCatalog` as before; `http` the axios
 * instance for the class lookups (without it, the class completion is off); `paramNames` a function answering
 * the API's input parameter names for `#{}` references in SQL strings. What comes before the cursor decides:
 * an import prefix proposes the package's classes; `Math.` / `BigDecimal.` propose a class's public members;
 * `#{` inside a string proposes the input parameters; a bare word proposes the script's own local variables
 * first, then the modules, then the keywords and the catalog.
 */
export function buildGroovyCompletionSource (readCatalog, options) {
  const opts = options || {}
  const http = opts.http
  const paramNames = typeof opts.paramNames === 'function' ? opts.paramNames : () => []
  return context => {
    const doc = context.state.doc.toString()
    const before = context.state.doc.sliceString(Math.max(0, context.pos - 200), context.pos)
    const typedWord = /\w+$/.exec(before)
    const typedLength = typedWord ? typedWord[0].length : 0
    const cursor = context.pos

    // an import: the package's classes, through the manager (decision ⑥ A)
    const importPrefix = importPrefixBefore(before)
    if (null !== importPrefix && http) {
      const [pkg, typed] = splitImportPrefix(importPrefix)
      // the packages the editor may offer: the allowed ones (decision ⑥ A: the sandbox's list, mirrored here
      // for the prefix; the manager answers the classes, and refuses a package that is not allowed)
      const packages = ['java.lang', 'java.util', 'java.util.regex', 'java.util.stream', 'java.util.function', 'java.math',
        'java.text', 'java.time', 'groovy.lang', 'groovy.transform']
      const packageOptions = packages
        .filter(name => name.startsWith(importPrefix) && name !== importPrefix)
        .map(name => ({ label: name, detail: 'package', type: 'namespace', apply: name, boost: 3 }))
      if (!packages.includes(pkg)) {
        // the prefix names a package partly ('java.u', 'jav', 'java.'): the packages that continue it
        return Promise.resolve(result(cursor, typed.length, packageOptions))
      }
      return classLookup(http, 'package', pkg).then(entries => {
        if (!entries) {
          return null
        }
        // 'import java.util.A' replaces the class name alone; 'import java.util.' lists the package
        return result(cursor, typed.length, entries
          .map(entry => {
            const score = matchScore(entry.name, typed)
            return score ? {
              label: entry.name,
              detail: 'class',
              type: 'class',
              info: entry.fullName,
              apply: entry.name,
              boost: score
            } : null
          })
          .filter(Boolean)
          .sort((a, b) => b.boost - a.boost))
      })
    }

    // a capitalized receiver: the class's public members (a static one for Math, an instance one for BigDecimal)
    const receiver = classNameBefore(before)
    if (receiver && http) {
      return classLookup(http, 'class', receiver.name).then(doc => {
        if (!doc) {
          return null
        }
        const members = doc.methods.concat(doc.fields)
        return result(cursor, receiver.typed.length, members
          .map(member => memberOption(member, receiver.typed))
          .filter(Boolean)
          .sort((a, b) => b.boost - a.boost))
      })
    }

    // #{ inside a string: the API's input parameters
    const paramRef = paramRefBefore(before)
    if (null !== paramRef) {
      return Promise.resolve(result(cursor, paramRef.length, paramNames()
        .map(name => ({ label: name, detail: 'param', type: 'variable', apply: name, boost: 2 * matchScore(name, paramRef) }))
        .filter(option => option.boost > 0)))
    }

    // a bare word: local variables, then the modules, then keywords and the flat catalog
    const catalog = normalizeCatalog(readCatalog())
    const prefix = dottedPrefixBefore(before)
    if (!prefix) {
      return null
    }
    const lastDot = prefix.lastIndexOf('.')
    const member = lastDot < 0 ? '' : prefix.slice(0, lastDot)
    const typed = prefix.slice(lastDot + 1)
    if (member) {
      // a module's member, as before; a lowercase receiver that is no module proposes nothing (no type inference)
      if (catalog.modules.length) {
        const module = catalog.modules.find(item => item.name === member)
        if (!module) {
          return null
        }
        const options = (module.methods || [])
          .map(method => methodOption(module, method, typed))
          .filter(Boolean)
          .sort((a, b) => b.boost - a.boost)
        return options.length ? { from: cursor - typed.length, options } : null
      }
    }
    const scored = []
    if (!member) {
      // the script's own variables first: what the author declared is what they mean
      for (const name of localVariables(doc)) {
        const score = matchScore(name, typed)
        if (score) {
          scored.push({ label: name, detail: 'variable', type: 'variable', apply: name, boost: 8 * score })
        }
      }
      for (const keyword of GROOVY_KEYWORDS) {
        const score = matchScore(keyword, typed)
        if (score && keyword.startsWith(typed.toLowerCase() || ' ')) {
          scored.push({ label: keyword, detail: 'keyword', type: 'keyword', apply: keyword, boost: 1 * score })
        }
      }
    }
    for (const item of catalog.modules) {
      const score = matchScore(item.name, typed)
      if (score && !member) {
        scored.push({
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
      if (member && !value.startsWith(member + '.')) {
        continue
      }
      const score = matchScore(value.slice(member ? member.length + 1 : 0), typed)
      if (!score) {
        continue
      }
      scored.push({
        label: hint.caption || value,
        detail: hint.meta,
        apply: value,
        type: /\( \)$/.test(value) ? 'method' : 'keyword',
        boost: (hint.score || 1) * score
      })
    }
    scored.sort((a, b) => b.boost - a.boost)
    return scored.length ? { from: cursor - prefix.length, options: scored } : null
  }
}
