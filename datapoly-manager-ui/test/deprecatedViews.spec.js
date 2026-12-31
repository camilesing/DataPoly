// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL, fileURLToPath } from 'node:url'

// Two pages that no router mounts any more. They are kept, not deleted — so they must say what
// they are, or the next reader takes them for living code
const DEAD = ['views/service/interface.vue', 'views/interface/swagger.vue']
const text = name => readFileSync(new NodeURL('../src/' + name, import.meta.url), 'utf8')

function sourceFiles (dir, out = []) {
  readdirSync(dir).forEach(name => {
    const full = join(dir, name)
    if (statSync(full).isDirectory()) {
      sourceFiles(full, out)
    } else if (/\.(vue|js)$/.test(name)) {
      out.push(full)
    }
  })
  return out
}

describe('the pages no router mounts are marked as deprecated', () => {
  it.each(DEAD)('%s opens with a notice saying it is deprecated and on its way out', name => {
    const source = text(name)
    expect(source.startsWith('<!--')).toBe(true)
    const notice = source.slice(0, source.indexOf('-->'))
    expect(notice).toContain('DEPRECATED')
    expect(notice).toContain('removed in a future version')
    expect(notice).toContain('not mounted on any router')
    expect(notice).toContain('Do not import')
  })

  it.each(DEAD)('%s carries @deprecated on its component options', name => {
    const script = text(name).slice(text(name).indexOf('<script>'))
    const options = script.indexOf('export default')
    const above = script.slice(0, options)
    expect(above.trim().endsWith('*/')).toBe(true)
    expect(above.slice(above.lastIndexOf('/**'))).toContain('@deprecated')
  })

  it('nothing imports them, and the router does not mount them', () => {
    const root = fileURLToPath(new NodeURL('../src', import.meta.url))
    const users = sourceFiles(root).filter(file => {
      const name = file.slice(root.length + 1)
      if (DEAD.includes(name)) {
        return false
      }
      return /service\/interface|interface\/swagger/.test(readFileSync(file, 'utf8'))
    })
    expect(users).toEqual([])
    expect(text('router/index.js')).toMatch(/\.\.\.extension\.routes/)
  })
})
