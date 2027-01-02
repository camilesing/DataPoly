// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import { loadViewOptions } from './helpers/sfcScript'

const source = readFileSync(new NodeURL('../src/views/interface/list.vue', import.meta.url), 'utf8')
const list = loadViewOptions('../../src/views/interface/list.vue')

/** The list page as the import's answer reaches it. */
function pageWithData (data) {
  return Object.assign({}, list.methods, {
    $t: (key, args) => args ? key + ':' + JSON.stringify(args) : key,
    $message: Object.assign(vi.fn(), { success: vi.fn() }),
    $alert: vi.fn(),
    $refs: { importInput: { click: vi.fn() } },
    loadData: vi.fn(),
    $http: vi.fn(() => Promise.resolve({ data: { code: 0, data } }))
  })
}

describe('the import answer of the interface list (round 3, C1)', () => {
  it('names the created, skipped and missing functions when the report has any, and stays quiet otherwise', async () => {
    const quiet = pageWithData({ assignments: 2, functionsImported: 0, functionsSkipped: [], functionsMissing: [] })
    quiet.handleImportFileChange({ target: { files: [{ name: 'a.json' }], value: 'x' } })
    await Promise.resolve()
    expect(quiet.$message.success).toHaveBeenCalledWith('interface.importSuccess')
    expect(quiet.$message).toHaveBeenCalledTimes(0)

    const loud = pageWithData({ assignments: 1, functionsImported: 1, functionsSkipped: ['other'], functionsMissing: ['ghost'] })
    loud.handleImportFileChange({ target: { files: [{ name: 'b.json' }], value: 'x' } })
    await Promise.resolve()
    expect(loud.$message).toHaveBeenCalledTimes(1)
    const shown = loud.$message.mock.calls[0][0]
    expect(shown.type).toBe('warning')
    expect(shown.message).toContain('interface.importReportFunctions:{"imported":1,"skipped":1,"missing":1}')
    expect(shown.message).toContain('interface.importMissingFunctions:{"names":"ghost"}')
    expect(source).toMatch(/report\.functionsSkipped/)
  })
})
