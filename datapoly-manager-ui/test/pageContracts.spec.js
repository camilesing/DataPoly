// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'
import zh from '../src/lang/zh-CN.js'
import en from '../src/lang/en-US.js'
import { loadViewOptions } from './helpers/sfcScript'

const source = relative => readFileSync(new NodeURL(relative, import.meta.url), 'utf8')

/** The opening tags of every element carrying `attribute`. */
function tagsWith (text, attribute) {
  const tags = []
  let from = 0
  for (;;) {
    const at = text.indexOf(attribute, from)
    if (at === -1) {
      return tags
    }
    tags.push(text.slice(text.lastIndexOf('<', at), text.indexOf('>', at) + 1))
    from = at + attribute.length
  }
}

// The backend answers 403 to these (DataSourceController: preTest is DATASOURCE X; the page
// behind the MCP tool's “view” reads /assignment/detail, API R); hiding what a user cannot use
// is the experience layer
describe('what the backend would refuse is not offered', () => {
  it('datasource dialogs: the test button (DATASOURCE X)', () => {
    const buttons = tagsWith(source('../src/views/datasource/list.vue'), '@click="handlePreTest(')
    expect(buttons).toHaveLength(2)
    buttons.forEach(button => expect(button).toMatch(/\sv-if="\$can\('DATASOURCE','X'\)"/))
  })

  it('MCP tools: the view button, which opens the interface detail page (API R)', () => {
    const [button] = tagsWith(source('../src/views/mcp/tool.vue'), '@click="handleLink(scope.$index, scope.row)"')
    expect(button).toMatch(/\sv-if="\$can\('API','R'\)"/)
  })
})

describe('copy and leftovers', () => {
  // Regression: the token-life field explained itself with the MCP tool's description tip
  it('the token life of an app client has a tip of its own, in both languages', () => {
    const client = source('../src/views/setting/client.vue')
    expect(client).toMatch(/\$t\('setting\.tokenLifeTip'\)/)
    // the page borrows nothing from the MCP pack
    expect(client).not.toMatch(/\$t\('mcp\./)
    expect(zh.setting.tokenLifeTip).toContain('短期')
    expect(en.setting.tokenLifeTip).toContain('Short-term')
  })

  it('the firewall and the self-service page log nothing', () => {
    expect(source('../src/views/setting/firewall.vue')).not.toMatch(/console\.log\(/)
    expect(source('../src/views/user/self.vue')).not.toMatch(/console\.log\(/)
  })
})

describe('self-service password change', () => {
  const rules = loadViewOptions('../../src/views/user/self.vue').data.call({ $t: key => key }).rules

  // Regression: the new password was held to 6 characters here, while the backend refuses
  // anything under 8 (the admin console's rule, 8-64)
  it('the new password is held to the backend policy, 8 at the least', () => {
    expect(rules.newPassword.find(rule => 'min' in rule)).toMatchObject({ min: 8 })
    expect(rules.confirmPassword.find(rule => 'min' in rule)).toMatchObject({ min: 8 })
  })

  // The old password is whatever the account has today — the demo accounts ship with a short
  // one — and the backend verifies it without a length rule: holding it to 8 would lock them in
  it('the old password has no length rule', () => {
    expect(rules.password.some(rule => 'min' in rule || 'max' in rule)).toBe(false)
  })

  it('the hint names the new minimum, in both languages', () => {
    expect(zh.user.passwordMinLength).toBe('最少8个字符')
    expect(en.user.passwordMinLength).toBe('Minimum 8 characters')
  })

  // Regression: the form-encoded body went out without its content type, so the browser sent it as
  // text/plain and the backend's @RequestParam never saw a value — every change failed with 400
  it('the request declares the form content type its qs.stringify body needs', () => {
    const text = source('../src/views/user/self.vue')
    const at = text.indexOf("url: '/datapoly/manager/api/v1/user/changePassword'")
    const call = text.slice(at, text.indexOf('data: qs.stringify(', at))
    expect(call).toMatch(/'Content-Type': 'application\/x-www-form-urlencoded'/)
  })
})
