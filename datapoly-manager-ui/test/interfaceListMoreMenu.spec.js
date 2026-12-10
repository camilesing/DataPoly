// Use of this source code is governed by a BSD-style license
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'

const view = loadViewOptions('../../src/views/interface/list.vue')
// relative to this spec (one level below test/), while loadViewOptions resolves against its helper
const template = readFileSync(new NodeURL('../src/views/interface/list.vue', import.meta.url), 'utf8')

/** The source of one element, opened at the first occurrence of `open` at or after `anchor`. */
function blockAt (anchor, open, close) {
  const start = template.indexOf(open, template.indexOf(anchor))
  expect(start).toBeGreaterThan(-1)
  return template.slice(start, template.indexOf(close, start))
}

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
})
