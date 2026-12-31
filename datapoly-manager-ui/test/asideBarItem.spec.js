// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, beforeEach } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { createRequire } from 'node:module'
import { parseComponent, compile } from 'vue-template-compiler'
import * as permissions from '../src/utils/permissions.js'
import * as menuVisibility from '../src/utils/menuVisibility.js'
import { setAuth } from '../src/utils/authStorage.js'
import { loadViewOptions } from './helpers/sfcScript'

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
  const { template } = parseComponent(sfc)
  const compiled = compile(template.content)
  if (compiled.errors.length) {
    throw new Error('template compile failed: ' + compiled.errors.join('\n'))
  }
  // the menu filter is not stubbed behind the component's back: it is the real one, asking the
  // real judge (utils/permissions.js), whose matrix each test installs
  // (the helper resolves paths from its own directory, one level further down)
  const options = loadViewOptions(relativePath.replace('../src/', '../../src/'), { '@/utils/menuVisibility': menuVisibility })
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

/** The menu under `router`, mounted; what the items report is collected in `vm.received`. */
function mount (router) {
  const Harness = Vue.extend({
    data: () => ({ received: [] }),
    render (h) {
      return h(AsideBarItem, { props: { router }, on: { setActivePath: path => this.received.push(path) } })
    }
  })
  const vm = new Harness().$mount()
  vm.items = [...vm.$el.querySelectorAll('button.stub-item')].map(item => item.getAttribute('data-index'))
  return vm
}

// A folder as a UI extension may contribute it: nested routes inside a folder of the menu
const folder = children => ({ path: '/ext', children: children })

beforeEach(() => {
  localStorage.clear()
  permissions.__resetForTest()
})

describe('asideBarItem: setActivePath', () => {
  // Regression: only the top-level item was wired to asideBar’s listener, so the click of an
  // item inside a submenu (i.e. every second-level page) updated nothing
  it('an item inside a submenu bubbles setActivePath up through every level', async () => {
    const vm = mount(folder([{ path: '/interface/module' }, { path: '/interface/list' }]))
    expect(vm.items).toEqual(['/interface/module', '/interface/list'])

    vm.$el.querySelectorAll('button.stub-item')[1].click()
    await Vue.nextTick()
    expect(vm.received).toEqual(['/interface/list'])

    vm.$destroy()
  })
})

describe('asideBarItem: what may enter the menu', () => {
  // Regression: the first level went through asideBar's filter (hidden, and the permission
  // matrix), the nested levels through none — a nested route that was hidden or that the user
  // may not read was rendered all the same
  it('a nested route that is hidden never enters the menu', () => {
    setAuth('role', 'ADMIN')
    expect(mount(folder([{ path: '/ext/a' }, { path: '/ext/b', hidden: true }, { path: '/ext/c' }])).items)
      .toEqual(['/ext/a', '/ext/c'])
  })

  it('a nested route the user has no read permission for does not either', () => {
    setAuth('role', 'USER')
    permissions.__installForTest({ MCP_CLIENT: ['R'] })

    const vm = mount(folder([{ path: '/mcp/client' }, { path: '/mcp/tool' }]))

    expect(vm.items).toEqual(['/mcp/client'])
    vm.$destroy()
  })

  it('for an ADMIN both nested routes are there', () => {
    setAuth('role', 'ADMIN')
    expect(mount(folder([{ path: '/mcp/client' }, { path: '/mcp/tool' }])).items).toEqual(['/mcp/client', '/mcp/tool'])
  })

  it('the admin-only console stays out of a nested level for a USER', () => {
    setAuth('role', 'USER')
    permissions.__installForTest({ MCP_CLIENT: ['R'], MCP_TOOL: ['R'] })

    expect(mount(folder([{ path: '/user/manage' }, { path: '/mcp/tool' }])).items).toEqual(['/mcp/tool'])
  })

  it('the same filter decides at every nesting depth', () => {
    // a USER: /user/manage is admin-only, so the inner folder keeps one item
    setAuth('role', 'USER')
    permissions.__installForTest({ MCP_CLIENT: ['R'], MCP_TOOL: ['R'] })

    const vm = mount(folder([
      { path: '/ext/inner', children: [{ path: '/mcp/tool' }, { path: '/user/manage' }] },
      { path: '/mcp/client' }
    ]))

    expect(vm.items).toEqual(['/mcp/tool', '/mcp/client'])
    vm.$destroy()
  })

  it('it is the one the first level goes through: both components import it from the same module', () => {
    const bar = readFileSync(new NodeURL('../src/components/asideBar/asideBar.vue', import.meta.url), 'utf8')
    const item = readFileSync(new NodeURL('../src/components/asideBar/asideBarItem.vue', import.meta.url), 'utf8')
    expect(bar).toContain('showBarItem(router)')
    expect(item).toContain('.filter(showBarItem)')
    // the route → module table lives in that module only; neither component keeps a copy
    expect(bar).not.toContain('ROUTE_MODULES')
    expect(item).not.toContain('ROUTE_MODULES')
    expect(readFileSync(new NodeURL('../src/utils/menuVisibility.js', import.meta.url), 'utf8')).toContain('ROUTE_MODULES')
  })
})
