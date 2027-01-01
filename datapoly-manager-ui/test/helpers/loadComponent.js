// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { createRequire } from 'node:module'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { parseComponent, compile } from 'vue-template-compiler'

// 项目没有组件级测试工具链：用构建自带的 vue-template-compiler 现场编译 SFC 再挂载。
// vue / element-ui 都经同一个 require 取得，保证只有一个 Vue 实例。
const nodeRequire = createRequire(import.meta.url)
const Vue = nodeRequire('vue')
Vue.use(nodeRequire('element-ui'))
Vue.config.productionTip = false
Vue.config.devtools = false
Vue.prototype.$t = key => key

let polyfilled = false

/**
 * Evaluates a small ES-module source file the way the component script is evaluated, so that every
 * `@codemirror/*` import of the page resolves to the one CommonJS build Node's require hands out.
 * (Node loads an ES module under require() as ESM, and the ESM build of a package is a second
 * instance of it: CodeMirror refuses extensions that cross the two.)
 */
function evaluateEsModule (fileUrl, requireOf) {
  const source = readFileSync(fileURLToPath(fileUrl), 'utf8')
  const exported = []
  const code = source
    .replace(/^(\s*)import\s+['"]([^'"]+)['"];?[ \t]*$/gm, "$1require('$2');")
    .replace(/^(\s*)import\s+\*\s+as\s+(\w+)\s+from\s+['"]([^'"]+)['"];?[ \t]*$/gm, "$1const $2 = require('$3');")
    .replace(/^(\s*)import\s+(\w+)\s+from\s+['"]([^'"]+)['"];?[ \t]*$/gm,
      "$1const $2 = (require('$3').default || require('$3'));")
    .replace(/^(\s*)import\s+\{([^}]*)\}\s+from\s+['"]([^'"]+)['"];?[ \t]*$/gm, "$1const {$2} = require('$3');")
    .replace(/^\s*export\s+\{([^}]*)\}\s*;?\s*$/gm, (_, names) => {
      exported.push(...names.split(',').map(name => name.trim().split(/\s+as\s+/).pop()).filter(Boolean))
      return ''
    })
    .replace(/^\s*export\s+(const|let|var|function|class)\s+(\w+)/gm, (_, kind, name) => {
      exported.push(name)
      return kind + ' ' + name
    })
  const module = { exports: {} }
  // a module's own relative imports resolve against that module
  const requireOfThisModule = specifier => requireOf(specifier, fileUrl)
  new Function('require', 'module', 'exports', code + '\nmodule.exports = { ' + exported.join(', ') + ' };')(requireOfThisModule, module, module.exports)
  return module.exports
}

/** jsdom lays nothing out and has no ResizeObserver: CodeMirror measures both. */
export function installDomPolyfills () {
  if (polyfilled) {
    return
  }
  polyfilled = true
  window.Range.prototype.getBoundingClientRect = () => ({ left: 0, right: 0, top: 0, bottom: 0, width: 0, height: 0 })
  window.Range.prototype.getClientRects = () => []
  if (typeof window.ResizeObserver === 'undefined') {
    window.ResizeObserver = class {
      observe () {}
      unobserve () {}
      disconnect () {}
    }
  }
  if (typeof window.requestAnimationFrame === 'undefined') {
    window.requestAnimationFrame = callback => setTimeout(callback, 16)
  }
}

/**
 * A single-file component compiled on the spot and mounted with the same Vue the build uses.
 * The script's imports are rewritten to require(): a namespace import binds to the module, a default
 * import to its default (or the module itself for packages that have none), a named import to the
 * named exports, and style / .vue side-effect imports are dropped.
 */
export function loadComponent (relativePath) {
  installDomPolyfills()
  const componentUrl = new URL(relativePath, import.meta.url)
  const sfc = readFileSync(fileURLToPath(componentUrl), 'utf8')
  const { template, script } = parseComponent(sfc)
  const compiled = compile(template.content)
  if (compiled.errors.length) {
    throw new Error('template compile failed: ' + compiled.errors.join('\n'))
  }
  const code = script.content
    .replace(/^\s*import\s+['"][^'"]+\.(css|less|scss|vue)['"];?\s*$/gm, '')
    .replace(/^\s*import\s+['"]([^'"]+)['"];?\s*$/gm, "require('$1');")
    .replace(/^(\s*)import\s+\*\s+as\s+(\w+)\s+from\s+['"]([^'"]+)['"];?[ \t]*$/gm, "$1const $2 = require('$3')")
    .replace(/^(\s*)import\s+(\w+)\s+from\s+['"]([^'"]+)['"];?[ \t]*$/gm,
      "$1const $2 = (require('$3').default || require('$3'))")
    .replace(/^(\s*)import\s+\{([^}]*)\}\s+from\s+['"]([^'"]+)['"];?[ \t]*$/gm, "$1const {$2} = require('$3')")
    .replace(/export default/, 'return')
  // a relative import is relative to the component, not to this helper; the page's own ES modules
  // are evaluated here rather than loaded by Node, see evaluateEsModule
  const evaluated = new Map()
  const componentRequire = (specifier, base) => {
    if (!specifier.startsWith('.')) {
      return nodeRequire(specifier)
    }
    const target = new URL(specifier, base || componentUrl)
    // a component the component uses: compiled and loaded the same way
    if (target.pathname.endsWith('.vue')) {
      return { default: loadComponent(target) }
    }
    if (!evaluated.has(target.href)) {
      evaluated.set(target.href, evaluateEsModule(target, componentRequire))
    }
    return evaluated.get(target.href)
  }
  const options = new Function('require', code)(componentRequire)
  return Vue.extend(Object.assign({}, options, {
    render: new Function(compiled.render),
    staticRenderFns: compiled.staticRenderFns.map(fn => new Function(fn))
  }))
}

export const tick = () => new Promise(resolve => setTimeout(resolve, 0))
export { Vue }
