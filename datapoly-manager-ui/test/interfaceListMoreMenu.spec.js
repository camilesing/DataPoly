// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi, beforeAll, afterAll, beforeEach } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { createRequire } from 'node:module'
import { loadViewOptions } from './helpers/sfcScript'
import * as permissions from '../src/utils/permissions.js'
import { setAuth } from '../src/utils/authStorage.js'

// vue is taken through the same require as the specs that mount a component: utils/permissions.js
// imports it too, and the page's watch only fires if both see one Vue
const Vue = createRequire(import.meta.url)('vue')

const view = loadViewOptions('../../src/views/interface/list.vue', { '@/utils/permissions': permissions })
// relative to this spec (one level below test/), while loadViewOptions resolves against its helper
const template = readFileSync(new NodeURL('../src/views/interface/list.vue', import.meta.url), 'utf8')

/** The source of one element, opened at the first occurrence of `open` at or after `anchor`. */
function blockAt (anchor, open, close) {
  const start = template.indexOf(open, template.indexOf(anchor))
  expect(start).toBeGreaterThan(-1)
  return template.slice(start, template.indexOf(close, start))
}

// jsdom leaves window.alert unimplemented; a refused switch save calls it
let nativeAlert
beforeAll(() => {
  nativeAlert = window.alert
  window.alert = vi.fn()
})
afterAll(() => {
  window.alert = nativeAlert
})

/** A context whose named handlers record their calls instead of doing anything. */
function recording (names) {
  const calls = []
  const ctx = {}
  names.forEach(name => { ctx[name] = (...args) => calls.push([name, ...args]) })
  return { ctx, calls }
}

describe('interface list: the 更多 menus', () => {
  it('routes each row-menu command to the handler of that row', () => {
    const { ctx, calls } = recording(['handleOnline', 'handlePublish', 'handleShowHistoryVersion', 'handleDelete'])
    const row = { id: 42 }
    for (const command of ['online', 'publish', 'history', 'delete']) {
      view.methods.handleMoreCommand.call(ctx, command, row)
    }
    expect(calls).toEqual([
      ['handleOnline', 0, row], ['handlePublish', 0, row],
      ['handleShowHistoryVersion', 0, row], ['handleDelete', 0, row]
    ])
  })

  it('gates the row-menu items like the buttons they replaced', () => {
    // go-online/publish need U, delete needs D on an offline row, version history is for
    // everyone: the conditions the row buttons carried before they moved into the menu
    const menu = blockAt('handleMoreCommand(command, scope.row)', '<el-dropdown-menu slot="dropdown">', '</el-dropdown-menu>')
    expect(menu).toMatch(/<el-dropdown-item v-if="\$can\('API','U'\) && scope\.row\.status===false"\s+command="online"/)
    expect(menu).toMatch(/<el-dropdown-item v-if="\$can\('API','U'\)"\s+command="publish"/)
    expect(menu).toMatch(/<el-dropdown-item command="history"/)
    expect(menu).toMatch(/<el-dropdown-item v-if="\$can\('API','D'\) && scope\.row\.status===false"\s+command="delete"/)

    // New Interface is the one toolbar action outside the menu, and keeps its own gate
    expect(template).toMatch(/<el-button v-if="\$can\('API','C'\)" type="primary"\s+size="mini"\s+icon="el-icon-document-add"\s+@click="handleCreate">/)
  })

  it('routes each toolbar command to its action', () => {
    const { ctx, calls } = recording(['handleBatchExport', 'triggerImport', 'openOnlineApiDoc'])
    for (const command of ['export', 'import', 'onlineDoc']) {
      view.methods.handleToolbarCommand.call(ctx, command)
    }
    expect(calls).toEqual([['handleBatchExport'], ['triggerImport'], ['openOnlineApiDoc']])
  })

  it('opens the file picker itself: the menu cannot host el-upload', () => {
    const input = { clicks: 0, click () { this.clicks++ } }
    view.methods.triggerImport.call({ $refs: { importInput: input } })
    expect(input.clicks).toBe(1)
  })

  it('uploads the picked file, and lets the same file be picked twice', () => {
    const { ctx, calls } = recording(['handleFileUpload'])
    const input = { files: [{ name: 'a.json' }], value: 'C:\\fakepath\\a.json' }

    view.methods.handleImportFileChange.call(ctx, { target: input })

    expect(calls).toEqual([['handleFileUpload', { file: { name: 'a.json' } }]])
    // reset before the upload, or picking the same file again would fire no change event
    expect(input.value).toBe('')

    // a cancelled picker uploads nothing
    view.methods.handleImportFileChange.call(ctx, { target: { files: [], value: '' } })
    expect(calls).toHaveLength(1)
  })

  it('toggles the online-doc switch from its label as well', () => {
    // a change made through v-model does not fire the switch's own change event, so the label
    // saves by itself
    const { ctx, calls } = recording(['hanldeSwitchApiDoc'])
    ctx.apiDocStatus = true

    view.methods.handleApiDocToggle.call(ctx)
    expect(ctx.apiDocStatus).toBe(false)
    view.methods.handleApiDocToggle.call(ctx)
    expect(ctx.apiDocStatus).toBe(true)
    expect(calls).toHaveLength(2)
  })

  // module/action as the controllers declare them: import needs API C, the param update
  // SYSTEM_PARAM U — the backend answers 403 regardless, this is the experience layer
  it('offers import and the online-doc switch only to users allowed to use them', () => {
    const toolbar = blockAt('handleToolbarCommand', '<el-dropdown-menu slot="dropdown">', '</el-dropdown-menu>')
    expect(toolbar).toMatch(/<el-dropdown-item v-if="\$can\('API','C'\)"\s+command="import"/)
    expect(toolbar).toMatch(/<el-dropdown-item v-if="\$can\('SYSTEM_PARAM','U'\)"\s+class="doc-switch-item"/)
  })

  describe('when the status of the online-doc switch is read', () => {
    // Regression: on a hard refresh or a direct visit created() runs before the permission matrix
    // arrives, and can() answers true to 'R' until then — every USER without R on SYSTEM_PARAM
    // drew a 403 on every visit. (The verdict is final once the matrix is in; ADMIN never waits.)
    const tick = () => Vue.nextTick()

    /** The page's computed + watch, wired by Vue itself (no template); $can is the real judge. */
    function pageOf () {
      const loaded = vi.fn()
      const loadData = vi.fn()
      const vm = new Vue({
        beforeCreate () {
          // what main.js hangs on the prototype
          this.$can = permissions.can
          this.$isAdmin = permissions.isAdmin
        },
        computed: { permissionSettled: view.computed.permissionSettled },
        watch: { permissionSettled: view.watch.permissionSettled },
        methods: Object.assign({}, view.methods, {
          loadApiDocOpenStatus: loaded,
          loadGroupList: vi.fn(),
          loadModuleList: vi.fn(),
          loadData
        })
      })
      return { vm, loaded, loadData }
    }

    const matrixOnItsWay = () => {
      setAuth('role', 'USER')
      permissions.__resetForTest()
    }
    const matrixIn = matrix => {
      setAuth('role', 'USER')
      permissions.__installForTest(matrix)
    }

    beforeEach(() => {
      localStorage.clear()
      permissions.__resetForTest()
    })

    it('the matrix still on its way: nothing is read on creation, nor once it arrives without U', async () => {
      // everyone else just drew a 403 on every visit
      matrixOnItsWay()
      const { vm, loaded, loadData } = pageOf()
      view.created.call(vm)
      expect(loaded).not.toHaveBeenCalled()
      expect(loadData).toHaveBeenCalledTimes(1)

      permissions.__installForTest({ API: ['R'] })
      await tick()
      expect(loaded).not.toHaveBeenCalled()
    })

    it('the matrix arrives with U: read once, by the watcher', async () => {
      matrixOnItsWay()
      const { vm, loaded } = pageOf()
      view.created.call(vm)

      permissions.__installForTest({ SYSTEM_PARAM: ['R', 'U'] })
      await tick()
      expect(loaded).toHaveBeenCalledTimes(1)
    })

    it('already in hand on creation (navigation inside the SPA): read at once, and not twice', async () => {
      matrixIn({ SYSTEM_PARAM: ['R', 'U'] })
      const { vm, loaded } = pageOf()
      view.created.call(vm)
      expect(loaded).toHaveBeenCalledTimes(1)

      await tick()
      expect(loaded).toHaveBeenCalledTimes(1)
    })

    it('ADMIN does not wait for the matrix: read at once, and not again once it arrives', async () => {
      setAuth('role', 'ADMIN')
      const { vm, loaded } = pageOf()
      view.created.call(vm)
      expect(loaded).toHaveBeenCalledTimes(1)

      permissions.__installForTest({ API: ['R'] })
      await tick()
      expect(loaded).toHaveBeenCalledTimes(1)
    })

    // U puts the switch on screen, but /param/value/query answers only R: read for a user with
    // U and no R, the request can only draw the 403 this gate exists to avoid
    it('U without R: the switch is offered, its status is not read', async () => {
      matrixIn({ SYSTEM_PARAM: ['U'] })
      const { vm, loaded } = pageOf()
      view.created.call(vm)
      await tick()
      expect(loaded).not.toHaveBeenCalled()
    })
  })

  describe('saving the online-doc switch', () => {
    const flush = () => new Promise(resolve => setTimeout(resolve, 0))
    // v-model has already flipped the switch when the save starts
    const switchPage = answer => ({
      apiDocStatus: false,
      loadApiDocOpenStatus: vi.fn(),
      $t: key => key,
      $http: { post: vi.fn(() => answer instanceof Error ? Promise.reject(answer) : Promise.resolve(answer)) }
    })

    // Regression: a failed save left the control showing the opposite of the actual state
    it('puts the switch back when the save is refused', async () => {
      const ctx = switchPage({ data: { code: 500, message: 'denied' } })
      view.methods.hanldeSwitchApiDoc.call(ctx)
      await flush()
      expect(ctx.apiDocStatus).toBe(true)
      expect(window.alert).toHaveBeenLastCalledWith('interface.operationFailed' + 'denied')
      expect(ctx.loadApiDocOpenStatus).not.toHaveBeenCalled()
    })

    it('puts it back as well when the request fails on the wire', async () => {
      const ctx = switchPage(new Error('down'))
      view.methods.hanldeSwitchApiDoc.call(ctx)
      await flush()
      expect(ctx.apiDocStatus).toBe(true)
    })

    it('a saved change is kept and followed by a fresh read of the status', async () => {
      const ctx = switchPage({ data: { code: 0 } })
      view.methods.hanldeSwitchApiDoc.call(ctx)
      await flush()
      expect(ctx.apiDocStatus).toBe(false)
      expect(ctx.loadApiDocOpenStatus).toHaveBeenCalledTimes(1)
    })
  })
})
