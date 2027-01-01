// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { URL as NodeURL } from 'node:url'

const source = relative => readFileSync(new NodeURL(relative, import.meta.url), 'utf8')

/** The whole opening tag of the element that carries `attribute` somewhere in it. */
function tagOf (text, attribute) {
  const at = text.indexOf(attribute)
  expect(at).toBeGreaterThan(-1)
  return text.slice(text.lastIndexOf('<', at), text.indexOf('>', at) + 1)
}

const list = source('../src/views/interface/list.vue')
const common = source('../src/views/interface/common.vue')
const serviceDetail = source('../src/views/service/detail.vue')

// The backend answers 403 to every one of these (ApiAssignmentController, VersionCommitController,
// SystemParamController); hiding what a user cannot use is the experience layer.
// Regression: these write entry points were offered to read-only users as well.
describe('write entry points are offered only to users the backend lets through', () => {
  it('interface list toolbar: import (API C) and the online-doc switch (SYSTEM_PARAM U)', () => {
    expect(tagOf(list, 'command="import"')).toMatch(/\sv-if="\$can\('API','C'\)"/)
    expect(tagOf(list, 'class="doc-switch-item"')).toMatch(/\sv-if="\$can\('SYSTEM_PARAM','U'\)"/)
  })

  it('interface form: save (C while creating, U afterwards), quick online (U), debug and parse (X)', () => {
    expect(tagOf(common, '@click="handleSave"'))
      // not in the version view either: saving there wrote the old snapshot over the draft without a word
      .toMatch(/\sv-if="!isOnlyShowDetail && !showVersionDetail && \$can\('API', isUpdatePage\(\) \? 'U' : 'C'\)"/)
    expect(tagOf(common, '@click="handleQuickOnline"'))
      .toMatch(/\sv-if="!isOnlyShowDetail && isUpdatePage\(\) && !showVersionDetail && \$can\('API','U'\)"/)
    expect(tagOf(common, '@click="handleDebug"')).toMatch(/\sv-if="!isOnlyShowDetail && \$can\('API','X'\)"/)
    expect(tagOf(common, '@click="handleParseInputParams"')).toMatch(/\sv-if="!isOnlyShowDetail && \$can\('API','X'\)"/)
  })

  it('version list: rollback (VERSION U)', () => {
    expect(tagOf(common, '@click="handleRevertVersionDetail')).toMatch(/\sv-if="\$can\('VERSION','U'\)"/)
  })

  it('online interface detail: switching the online version (API U, it deploys)', () => {
    expect(tagOf(serviceDetail, '@click="handleSwitchVersion(interfaceDetail)"')).toMatch(/\sv-if="\$can\('API','U'\)"/)
  })
})

// Regression: on the detail page and inside a version snapshot every other input was
// disabled, these two stayed editable
describe('the read-only views of an interface leave nothing editable', () => {
  it('description and data format follow isOnlyShowDetail like the other inputs', () => {
    expect(tagOf(common, 'v-model="createParam.description"')).toMatch(/\s:disabled="isOnlyShowDetail"/)
    expect(tagOf(common, 'v-model="item.value"')).toMatch(/\s:disabled="isOnlyShowDetail"/)
  })
})

describe('small source-level contracts', () => {
  it('the header dropdown names its slot (slot, not solt)', () => {
    const dropdown = source('../src/components/userDropdown/index.vue')
    expect(dropdown).toMatch(/<el-dropdown-menu slot="dropdown">/)
    expect(dropdown).not.toMatch(/solt=/)
  })

  it('the script editor logs nothing when it is reset', () => {
    expect(source('../src/components/codeEditer/scriptEditer.vue')).not.toMatch(/console\.log\(/)
  })

  // CodeMirror 6: the three editors sit on the one wrapper, which carries the setup (active line,
  // bracket matching, history, search, fold); no editor talks to CodeMirror 5 or sizes itself
  // 字体随设置: the editors' font is the theme's code-font token, not a number of their own — a deployment
  // or an extension UI changes it in one place
  it('the editors take their font size from the theme token, and the zoom layout is the wrapper\'s compartment', () => {
    const theme = source('../src/components/codeEditer/languages/theme.js')
    expect(theme).toMatch(/fontSize: 'var\(--dp-font-code, 13px\)'/)
    expect(source('../src/styles/variables.css')).toMatch(/--dp-font-code: 13px;/)
    const wrapper = source('../src/components/codeEditer/CodeEditor6.vue')
    expect(wrapper).toMatch(/zoomCompartment\.reconfigure\(this\.zoomExtensions\(next\)\)/)
    expect(wrapper).toMatch(/key: 'Escape', run: \(\) => \{ this\.\$emit\('zoom-off'\); return true \}/)
  })

  it('the three editors are on the CodeMirror 6 wrapper and nothing else', () => {
    ;['multiSqlEditer.vue', 'graphqlEditer.vue', 'scriptEditer.vue'].forEach(name => {
      const text = source('../src/components/codeEditer/' + name)
      expect(text).toMatch(/import CodeEditor6 from '.\/CodeEditor6.vue'/)
      expect(text).not.toMatch(/codemirror\/addon|codemirror\/lib|vue-codemirror|vue2-ace-editor|setSize\(/)
    })
    expect(source('../src/main.js')).not.toMatch(/vue-codemirror|codemirror\/lib\/codemirror.css/)
  })
})
