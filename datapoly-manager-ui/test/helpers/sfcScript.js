// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { parseComponent } from 'vue-template-compiler'

const nodeRequire = createRequire(import.meta.url)

/**
 * A page's script as a plain options object — no template, no mounting: tests drive single
 * methods against a context of their own. Default imports the page pulls in for rendering are
 * stubbed, since nothing here renders, and side-effect imports (styles, icon fonts) are dropped.
 *
 * The utilities a method under test calls are not stubbed behind the page's back:
 * `namedImports` maps the module specifier as the page writes it to the real module the test
 * imports itself — a namespace for `import { a } from`, the module itself for a default import —
 * e.g. loadViewOptions('../src/views/login/index.vue', { '@/utils/authStorage': authStorage }).
 * A specifier the test does not hand in resolves to empty values. A namespace import
 * (`import * as x from`) is bound the same way as a default one: to the module the test hands in.
 */
export function loadViewOptions (relativePath, namedImports) {
  const sfc = readFileSync(new URL(relativePath, import.meta.url), 'utf8')
  const script = parseComponent(sfc).script.content
    .replace(/^\s*import\s+Vue\s+from\s+['"][^'"]+['"];?\s*$/gm, "const Vue = require('vue');")
    .replace(/^\s*import\s+['"][^'"]+['"];?\s*$/gm, '')
    .replace(/^\s*import\s+\*\s+as\s+(\w+)\s+from\s+['"]([^'"]+)['"];?\s*$/gm,
      (_, name, from) => 'const ' + name + ' = (__named[' + JSON.stringify(from) + '] || {})')
    .replace(/^\s*import\s+(\w+)\s+from\s+['"]([^'"]+)['"];?\s*$/gm,
      (_, name, from) => 'const ' + name + ' = (__named[' + JSON.stringify(from) + '] || {})')
    .replace(/^\s*import\s+\{([^}]*)\}\s+from\s+['"]([^'"]+)['"];?\s*$/gm, (_, names, from) => {
      const bindings = names.split(',').map(name => name.trim().replace(/\s+as\s+/, ': ')).filter(Boolean)
      return 'const { ' + bindings.join(', ') + ' } = (__named[' + JSON.stringify(from) + '] || {})'
    })
    .replace(/export default/, 'return')
  const bindings = namedImports || {}
  try {
    return new Function('require', '__named', script)(nodeRequire, bindings)
  } catch (error) {
    if (!(error instanceof SyntaxError)) {
      throw error
    }
    // JSX in the script (a renderContent method): Function cannot parse it, the build's JSX preset can
    const { transformSync } = nodeRequire('@babel/core')
    const compiled = transformSync(script, {
      babelrc: false,
      configFile: false,
      sourceType: 'script',
      // the page's `export default` has already become a top-level `return`
      parserOpts: { allowReturnOutsideFunction: true },
      presets: [[nodeRequire.resolve('@vue/babel-preset-jsx')]]
    }).code
    return new Function('require', '__named', compiled)(nodeRequire, bindings)
  }
}

/** The page calls the axios instance itself for POSTs and its .get for reads. */
export function httpOf (handler) {
  const http = handler
  http.get = handler
  return http
}
