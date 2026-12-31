// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
// jsdom replaces the global URL with its own class, which node:fs refuses
import { URL as NodeURL, fileURLToPath } from 'node:url'
import zh from '../src/lang/zh-CN.js'
import en from '../src/lang/en-US.js'
import { loadViewOptions } from './helpers/sfcScript'

function flat (obj, prefix = '', out = {}) {
  Object.keys(obj).forEach(key => {
    const value = obj[key]
    const full = prefix ? prefix + '.' + key : key
    if (value && typeof value === 'object' && !Array.isArray(value)) {
      flat(value, full, out)
    } else {
      out[full] = value
    }
  })
  return out
}

const messages = { 'zh-CN': flat(zh), 'en-US': flat(en) }

function sourceFiles (dir, out = []) {
  readdirSync(dir).forEach(name => {
    const full = join(dir, name)
    if (statSync(full).isDirectory()) {
      if (name !== 'assets') {
        sourceFiles(full, out)
      }
    } else if (/\.(vue|js)$/.test(name)) {
      out.push(full)
    }
  })
  return out
}

// Every literal key the sources pass to $t(), with the files using it
function usedKeys () {
  const used = new Map()
  const root = fileURLToPath(new NodeURL('../src', import.meta.url))
  sourceFiles(root).forEach(file => {
    const text = readFileSync(file, 'utf8')
    for (const match of text.matchAll(/\$t\(\s*(['"`])([^'"`$]+)\1/g)) {
      if (!used.has(match[2])) {
        used.set(match[2], file)
      }
    }
  })
  return used
}

describe('language packs', () => {
  it('zh-CN 与 en-US 的词条一一对应（同一批键、同一顺序）', () => {
    expect(Object.keys(messages['en-US'])).toEqual(Object.keys(messages['zh-CN']))
  })

  it('every key the sources pass to $t() exists', () => {
    // Regression: five keys were referenced but defined nowhere, so the raw key name was
    // what the interface showed
    const dynamicPrefixes = []
    const missing = []
    usedKeys().forEach((file, key) => {
      if (key in messages['zh-CN'] && key in messages['en-US']) {
        return
      }
      // a key built at runtime keeps only its prefix here (e.g. userManage.modules.<MODULE>)
      key.endsWith('.') ? dynamicPrefixes.push(key) : missing.push(key + ' <- ' + file)
    })
    expect(missing).toEqual([])
    expect(dynamicPrefixes).toEqual(['userManage.modules.'])
  })

  it('the keys that were missing are in place, next to their neighbours', () => {
    expect(messages['zh-CN']['mcp.addFailed']).toBe('添加失败:')
    expect(messages['en-US']['mcp.addFailed']).toBe('Failed to add:')
    expect(messages['zh-CN']['service.parseError']).toBe('错误信息')
    expect(messages['en-US']['service.parseError']).toBe('Error')
    expect(messages['zh-CN']['service.confirm']).toBe('确认')
    expect(messages['en-US']['service.confirm']).toBe('Confirm')
    expect(messages['zh-CN']['setting.confirm']).toBe('确认')
    expect(messages['en-US']['setting.confirm']).toBe('Confirm')
    expect(messages['zh-CN']['setting.updateFailed']).toBe('修改失败:')
    expect(messages['en-US']['setting.updateFailed']).toBe('Failed to update:')
  })

  it('the export names its failure in both languages', () => {
    expect(messages['zh-CN']['interface.exportFailed']).toBe('导出失败,')
    expect(messages['en-US']['interface.exportFailed']).toBe('Export failed,')
  })

  // Regression: copy that named the wrong thing
  it('错字：数据源的提示、Manager 的前端、删除的是模块', () => {
    expect(messages['zh-CN']['datasource.deleteFailed']).toBe('删除数据源失败')
    expect(messages['zh-CN']['datasource.loadFailed']).toBe('加载数据源列表失败:')
    expect(messages['zh-CN']['about.moduleUi']).toContain('前端')
    expect(messages['zh-CN']['module.confirmDelete']).toBe('此操作将删除此模块ID=')
    expect(messages['en-US']['module.confirmDelete']).toBe('Are you sure to delete this module ID=')
  })

  it('在线接口卡片把 createTime 标成创建时间', () => {
    const search = readFileSync(new NodeURL('../src/views/service/search.vue', import.meta.url), 'utf8')
    expect(search).toMatch(/\$t\('service\.createTime'\) \}\}: \{\{ item\.createTime \}\}/)
    expect(search).not.toMatch(/service\.onlineTime/)
  })

  it('语言切换提示使用 common.languageSwitchSuccess（切换后的语言）', () => {
    const switcher = loadViewOptions('../../src/components/languageSwitch/index.vue')
    const ctx = Object.assign({}, switcher.data(), switcher.methods, {
      $i18n: { locale: '' },
      $t: key => key,
      $message: vi.fn()
    })
    switcher.methods.handleSetLanguage.call(ctx, 'en-US')
    expect(ctx.$i18n.locale).toBe('en-US')
    expect(ctx.$message).toHaveBeenLastCalledWith({ message: 'common.languageSwitchSuccess', type: 'success' })
  })
})
