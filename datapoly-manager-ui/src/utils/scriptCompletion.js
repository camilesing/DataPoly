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
    return { items: catalog, modules: [], snippets: [], chains: [], functions: [] }
  }
  return {
    items: (catalog && catalog.items) || [],
    modules: (catalog && catalog.modules) || [],
    snippets: (catalog && catalog.snippets) || [],
    chains: (catalog && catalog.chains) || [],
    functions: (catalog && catalog.functions) || []
  }
}

/** `fn.double(LONG n, STRING who = 'x') -> Integer`: the shared function's signature as the tooltip shows it. */
export function functionSignature (fn) {
  const params = (fn.parameters || []).map(param => {
    const type = param.type ? param.type + ' ' : ''
    const name = param.name + (param.defaultValue ? " = '" + param.defaultValue + "'" : '')
    // an optional parameter in brackets, type included: [LONG times = '2']
    return param.required ? type + name : '[' + type + name + ']'
  }).join(', ')
  return 'fn.' + fn.name + '(' + params + ')' + (fn.returns ? ' -> ' + fn.returns : '')
}

/** The documentation of a shared function for the completion's info: signature, description, the link to its page. */
export function functionInfo (fn) {
  let text = functionSignature(fn)
  if (fn.description) {
    text += '\n\n' + fn.description
  }
  if (fn.id) {
    // the function's page is behind SCRIPT_FUNCTION R — the USER's default, so the link is always honest
    text += '\n\n#open:/interface/function/detail?id=' + fn.id + '\n'
  }
  return text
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

/**
 * What the cursor is on, for the hover (C2): a member call (`db.selectAll(`, `.eq(` on the table chain) or a class
 * name the script may name (`BigDecimal`). Answers { kind, receiver, name, from, to, line } with the document
 * positions of the word under the cursor, or null when the cursor is on nothing the catalog documents.
 */
export function hoverTargetAt (doc, pos) {
  if (pos < 0 || pos > doc.length) {
    return null
  }
  const lineStart = doc.lastIndexOf('\n', pos - 1) + 1
  const lineEnd = doc.indexOf('\n', pos)
  const line = doc.slice(lineStart, lineEnd < 0 ? doc.length : lineEnd)
  const at = pos - lineStart
  // the word at the cursor: the cursor may sit just after its last character
  const words = /[\w$]+/g
  let m
  let word = null
  while ((m = words.exec(line)) !== null) {
    if (m.index <= at && at <= m.index + m[0].length) {
      word = { text: m[0], start: m.index, end: m.index + m[0].length }
    }
  }
  if (!word) {
    return null
  }
  const before = line.slice(0, word.start)
  const dotted = /([\w$]+)\.$/.exec(before)
  if (dotted) {
    return { kind: 'member', receiver: dotted[1], name: word.text, from: lineStart + word.start, to: lineStart + word.end, line }
  }
  // a method on the result of a call: `.where().eq(` — the chain, whatever the receiver reads like
  if (/\)\s*\.$/.test(before) || /\)\.$/.test(before)) {
    return { kind: 'member', receiver: ')', name: word.text, from: lineStart + word.start, to: lineStart + word.end, line }
  }
  if (/^[A-Z]/.test(word.text)) {
    return { kind: 'class', name: word.text, from: lineStart + word.start, to: lineStart + word.end, line }
  }
  return { kind: 'name', name: word.text, from: lineStart + word.start, to: lineStart + word.end, line }
}

const CODE = '`'

/** Renders a method's documentation as the hover's markdown-lite: the signature, the return type, the doc. */
export function methodMarkdown (ownerName, method) {
  const params = (method.params || []).map(param => (param.type ? param.type + ' ' : '') + param.name).join(', ')
  let text = CODE + ownerName + '.' + method.name + '(' + params + ')' + CODE
  if (method.returns) {
    text += '  →  ' + CODE + method.returns + CODE
  }
  if (method.doc) {
    text += '\n\n' + method.doc
  }
  return text
}

/** Renders a class document (the class lookup's answer): its constructors, then its methods, then its fields. */
export function classMarkdown (doc) {
  if (!doc) {
    return null
  }
  const lines = [CODE + doc.fullName + CODE]
  const members = []
  for (const constructor of doc.constructors || []) {
    members.push(constructor.signature)
  }
  for (const method of doc.methods || []) {
    members.push(method.signature + (method.staticMember ? '  (static)' : ''))
  }
  for (const field of doc.fields || []) {
    members.push(field.signature + (field.staticMember ? '  (static)' : ''))
  }
  if (members.length) {
    lines.push('')
    for (const member of members.slice(0, 40)) {
      lines.push(CODE + member + CODE)
    }
    if (members.length > 40) {
      lines.push('… ' + (members.length - 40) + ' more')
    }
  }
  return lines.join('\n')
}

/**
 * The hover's text for a target: a module's method from the catalog, a chain method from the catalog's chains
 * (a `.eq(` after `db.table(` on the line is the chain whatever the receiver reads like), `db.table` itself,
 * a module's own list, or a class from the class lookup. Null when there is nothing to say.
 */
export function hoverInfoFor (target, catalog, classDoc) {
  if (!target) {
    return null
  }
  const normalized = normalizeCatalog(catalog)
  if (target.kind === 'class') {
    return classMarkdown(classDoc)
  }
  if (target.kind === 'member') {
    // a shared function: fn.name( documents from the functions the registry holds
    if (target.receiver === 'fn' && normalized.functions.length) {
      const fn = normalized.functions.find(item => item.name === target.name)
      if (fn) {
        return functionInfo(fn).replace('#open:', 'open: ')
      }
    }
    const module = normalized.modules.find(item => item.name === target.receiver)
    if (module) {
      const method = (module.methods || []).find(item => item.name === target.name)
      if (method) {
        return methodMarkdown(module.name, method)
      }
      return moduleInfo(module)
    }
    const chains = normalized.chains || []
    const onChain = /\bdb\.table\s*\(/.test(target.line)
    if (onChain) {
      for (const chain of chains) {
        const method = (chain.methods || []).find(item => item.name === target.name)
        if (method) {
          return methodMarkdown(chain.name, method)
        }
      }
    }
    return null
  }
  const module = normalized.modules.find(item => item.name === target.name)
  return module ? moduleInfo(module) : null
}

/**
 * The hover source of the Groovy editor (C2): the cursor on a module call, a chain method or a class name shows
 * what the catalog documents. `readCatalog` as for the completion; `http` for the class lookups (without it a
 * class name shows nothing). A CodeMirror 6 hover source: answers { pos, create } or null.
 */
export function buildGroovyHover (readCatalog, options) {
  const opts = options || {}
  const http = opts.http
  return async (view, pos) => {
    const doc = view.state.doc.toString()
    const target = hoverTargetAt(doc, pos)
    if (!target || (target.kind === 'name' && !/^[a-z]+$/.test(target.name))) {
      return null
    }
    const catalog = normalizeCatalog(readCatalog())
    let text
    if (target.kind === 'class') {
      if (!http) {
        return null
      }
      text = classMarkdown(await classLookup(http, 'class', target.name))
    } else {
      text = hoverInfoFor(target, catalog, null)
    }
    // a CodeMirror 6 tooltip: { pos, create } where create answers { dom }
    return text ? { pos: { from: target.from, to: target.to }, create: () => tooltipDom(text) } : null
  }
}

/** The hover's DOM: markdown-lite — backticked spans in monospace, blank lines skipped. */
function tooltipDom (text) {
  const dom = document.createElement('div')
  dom.className = 'cm-groovy-hover'
  for (const block of text.split('\n')) {
    if (!block.trim()) {
      continue
    }
    const line = document.createElement('div')
    let rest = block
    while (rest.length) {
      const tick = rest.indexOf(CODE)
      if (tick < 0) {
        line.appendChild(document.createTextNode(rest))
        break
      }
      const close = rest.indexOf(CODE, tick + 1)
      if (close < 0) {
        line.appendChild(document.createTextNode(rest))
        break
      }
      line.appendChild(document.createTextNode(rest.slice(0, tick)))
      const code = document.createElement('code')
      code.textContent = rest.slice(tick + 1, close)
      line.appendChild(code)
      rest = rest.slice(close + 1)
    }
    dom.appendChild(line)
  }
  return { dom }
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
    if (member === 'fn' && catalog.functions.length) {
      // the shared functions: fn. proposes what the registry holds, each with its signature and doc (D5)
      return result(cursor, typed.length, catalog.functions
        .map(fn => {
          const score = matchScore(fn.name, typed)
          return score ? {
            label: fn.name,
            detail: fn.returns || 'function',
            type: 'function',
            info: functionInfo(fn),
            boost: 3 * score,
            apply: (view, completion, from, to) => {
              view.dispatch({
                changes: { from, to, insert: fn.name + '()' },
                selection: { anchor: from + fn.name.length + 1 },
                scrollIntoView: true
              })
            }
          } : null
        })
        .filter(Boolean)
        .sort((a, b) => b.boost - a.boost))
    }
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
