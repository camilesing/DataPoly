// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { loadComponent, Vue, tick } from './helpers/loadComponent'

const GraphqlEditer = loadComponent('../../src/components/codeEditer/graphqlEditer.vue')

function mountWith (content) {
  const Parent = Vue.extend({
    data: () => ({ text: content }),
    render (h) {
      return h(GraphqlEditer, { ref: 'editor', props: { content: this.text, editorHeightNum: 300 } })
    }
  })
  const parent = new Parent().$mount()
  return { parent, editor: parent.$refs.editor }
}

describe('graphqlEditer 在 CodeMirror 6 上', () => {
  it('挂载后文档是 content，queryContent 读回同一段', async () => {
    const mounted = mountWith('type Query {\n  users(id: Long): [User]\n}')
    await tick()
    expect(mounted.editor.queryContent()).toEqual(['type Query {\n  users(id: Long): [User]\n}'])
    expect(mounted.editor.$el.querySelector('.cm-content').textContent).toContain('type Query')
    mounted.parent.$destroy()
  })

  it('片段按钮把 type Query / @sql 模板插进文档', async () => {
    const mounted = mountWith('')
    await tick()
    mounted.editor.addSnippet('query')
    expect(mounted.editor.queryContent()[0]).toContain('type Query {')
    expect(mounted.editor.queryContent()[0]).toContain('@sql(sql: """')
    mounted.editor.addSnippet('sql')
    expect(mounted.editor.queryContent()[0]).toContain('<if test=""></if>"""')
    mounted.editor.addSqlTag('foreach')
    expect(mounted.editor.queryContent()[0]).toContain('<foreach open="("')
    mounted.parent.$destroy()
  })

  it('resetEditor 换掉整段文档', async () => {
    const mounted = mountWith('old sdl')
    await tick()
    mounted.editor.resetEditor('type User { id: Long }')
    await tick()
    expect(mounted.editor.queryContent()).toEqual(['type User { id: Long }'])
    expect(mounted.editor.$el.querySelector('.cm-content').textContent).toBe('type User { id: Long }')
    mounted.parent.$destroy()
  })

  it('@sql 块字符串在编辑器里被当作字符串高亮，跨行且到 """ 结束', async () => {
    const mounted = mountWith('type Query {\n  a: String @sql(sql: """SELECT 1\n  <if test="x">y</if>""")\n  b: String\n}')
    await tick()
    await settle()
    // the document is highlighted (token spans inside the lines) and the two lines are there whole;
    // which tokens are strings is pinned on the parser itself in languages.spec.js
    const lines = [...mounted.editor.$el.querySelectorAll('.cm-line')]
    expect(lines.map(line => line.textContent)).toEqual([
      'type Query {',
      '  a: String @sql(sql: """SELECT 1',
      '  <if test="x">y</if>""")',
      '  b: String',
      '}'
    ])
    expect(mounted.editor.$el.querySelectorAll('.cm-line span[class]').length).toBeGreaterThan(0)
    mounted.parent.$destroy()
  })
})

const settle = () => new Promise(resolve => setTimeout(resolve, 60))
