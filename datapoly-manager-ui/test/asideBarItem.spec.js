// Use of this source code is governed by a BSD license
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { createRequire } from 'node:module'
import { parseComponent, compile } from 'vue-template-compiler'

// No component test toolchain in this project: compile the SFC with the build’s own
// vue-template-compiler and mount it (as test/multiSqlEditer.spec.js does). The Element menu
// parts are replaced by plain stubs — only the wiring between the recursive items matters here.
const nodeRequire = createRequire(import.meta.url)
const Vue = nodeRequire('vue')
Vue.config.productionTip = false
Vue.config.devtools = false
Vue.prototype.$t = key => key

function loadComponent (relativePath) {
  const sfc = readFileSync(new NodeURL(relativePath, import.meta.url), 'utf8')
  const { template, script } = parseComponent(sfc)
  const compiled = compile(template.content)
  if (compiled.errors.length) {
    throw new Error('template compile failed: ' + compiled.errors.join('\n'))
  }
  const options = new Function('require', script.content.replace(/export default/, 'return'))(nodeRequire)
  return Vue.extend(Object.assign({}, options, {
    render: new Function(compiled.render),
    staticRenderFns: compiled.staticRenderFns.map(fn => new Function(fn))
  }))
}

const AsideBarItem = loadComponent('../src/components/asideBar/asideBarItem.vue')
// The item references itself by name for the nested level, as it does in the app
Vue.component('asideBarItem', AsideBarItem)
Vue.component('el-submenu', {
  render (h) { return h('div', { class: 'stub-submenu' }, this.$slots.default) }
})
Vue.component('el-menu-item', {
  props: { index: String },
  render (h) {
    return h('button', { class: 'stub-item', attrs: { 'data-index': this.index }, on: { click: () => this.$emit('click') } }, this.$slots.default)
  }
})

describe('asideBarItem: setActivePath', () => {
  // Regression: only the top-level item was wired to asideBar’s listener, so the click of an
  // item inside a submenu (i.e. every second-level page) updated nothing
  it('an item inside a submenu bubbles setActivePath up through every level', async () => {
    const folder = {
      path: '/interface',
      children: [{ path: '/interface/module' }, { path: '/interface/list' }]
    }
    const Harness = Vue.extend({
      data: () => ({ received: [] }),
      render (h) {
        return h(AsideBarItem, { props: { router: folder }, on: { setActivePath: path => this.received.push(path) } })
      }
    })
    const vm = new Harness().$mount()
    const items = vm.$el.querySelectorAll('button.stub-item')
    expect([...items].map(item => item.getAttribute('data-index'))).toEqual(['/interface/module', '/interface/list'])

    items[1].click()
    await Vue.nextTick()
    expect(vm.received).toEqual(['/interface/list'])

    vm.$destroy()
  })
})
