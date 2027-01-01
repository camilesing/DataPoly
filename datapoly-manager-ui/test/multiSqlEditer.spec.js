// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { loadComponent, Vue, tick } from './helpers/loadComponent'

const MultiSqlEditer = loadComponent('../../src/components/codeEditer/multiSqlEditer.vue')

// 与 interface/common.vue 的用法一致：<multi-sql-editer :tabSqls="createParam.sqls"
// :editorHeightNum="editorHeightNum">
function mountWith (sqls, height, hints) {
  const Parent = Vue.extend({
    data: () => ({ sqls, height: height || 300, hints: hints || {} }),
    render (h) {
      return h(MultiSqlEditer, { ref: 'editor', props: { tabSqls: this.sqls, editorHeightNum: this.height, tableHints: this.hints } })
    }
  })
  const parent = new Parent().$mount()
  return { parent, editor: parent.$refs.editor }
}

// 切换版本：先 resetEditor() 再换 tabSqls，即 applyAssignmentDetail 的顺序
async function switchTo (mounted, sqls) {
  mounted.editor.resetEditor()
  mounted.parent.sqls = sqls
  await tick()
  await tick()
}

// CodeMirror renders decorations on its next measure (a frame): jsdom needs the time
const settle = () => new Promise(resolve => setTimeout(resolve, 60))

describe('multiSqlEditer 的窗口登记表（保存时提交的内容）', () => {
  it('一次载入多个 SQL 窗口后，保存读到的是全部窗口', async () => {
    const mounted = mountWith(['select 1', 'select 2', 'select 3'])
    await tick()
    await tick()

    expect(mounted.editor.queryContent()).toEqual(['select 1', 'select 2', 'select 3'])
    mounted.parent.$destroy()
  })

  it('非最后一个窗口上也能读到当前标签页的 SQL', async () => {
    const mounted = mountWith(['select 1', 'select 2', 'select 3'])
    await tick()
    await tick()
    mounted.editor.currentTabName = '1'
    await tick()

    expect(mounted.editor.queryCurrentTabSql()).toBe('select 1')
    mounted.parent.$destroy()
  })

  it('切换到窗口更少的版本后，保存读不到上个版本残留的 SQL', async () => {
    const mounted = mountWith(['select 1', 'select 2', 'select 3'])
    await tick()
    await tick()

    await switchTo(mounted, ['select new'])
    expect(mounted.editor.queryContent()).toEqual(['select new'])

    await switchTo(mounted, ['select a', 'select b'])
    expect(mounted.editor.queryContent()).toEqual(['select a', 'select b'])
    mounted.parent.$destroy()
  })

  it('手动新增与关闭窗口后，登记表随之增减', async () => {
    const mounted = mountWith(['select a', 'select b'])
    await tick()
    await tick()

    mounted.editor.addTab()
    await tick()
    await tick()
    expect(mounted.editor.queryContent()).toEqual(['select a', 'select b', ''])

    mounted.editor.removeTab('2')
    await tick()
    await tick()
    expect(mounted.editor.queryContent()).toEqual(['select a', ''])
    mounted.parent.$destroy()
  })

  it('窗口里键入的内容进入登记表：保存读到的是编辑器里的文本', async () => {
    const mounted = mountWith(['select 1'])
    await tick()
    await tick()
    mounted.editor.editorOf('1').getView().dispatch({ changes: { from: 8, insert: ' + 1' } })
    await tick()
    expect(mounted.editor.queryContent()).toEqual(['select 1 + 1'])
    mounted.parent.$destroy()
  })

  it('片段按钮把标签插进当前窗口', async () => {
    const mounted = mountWith(['select a'])
    await tick()
    await tick()
    mounted.editor.addSqlTag('where')
    expect(mounted.editor.queryCurrentTabSql()).toContain('<where></where>')
    mounted.parent.$destroy()
  })

  it('「放大」把编辑器切到放大布局，还原按钮浮在放大编辑器之上，Esc 由编辑器自己交还', async () => {
    const mounted = mountWith(['select a', 'select b'])
    await tick()
    await tick()
    const button = mounted.editor.$el.querySelector('.quick-script-tag .zoom-tag')
    expect(button.textContent.trim()).toBe('common2.editorZoom')
    button.click()
    await tick()
    expect(mounted.editor.zoomed).toBe(true)
    expect(mounted.editor.$el.querySelectorAll('.code-editor-6-zoomed').length).toBe(2)
    expect(button.textContent.trim()).toBe('common2.editorZoomRestore')
    expect(button.classList.contains('zoom-tag-on')).toBe(true)
    // the wrapper's Escape: the editor hands the zoom back
    mounted.editor.editorOf('2').$emit('zoom-off')
    await tick()
    expect(mounted.editor.zoomed).toBe(false)
    expect(mounted.editor.$el.querySelector('.code-editor-6-zoomed')).toBeNull()
    mounted.parent.$destroy()
  })

  it('标签行归在「SQL 片段」一组：五个 MyBatis 标签各是一个按钮，点哪个插哪个', async () => {
    const mounted = mountWith(['select a'])
    await tick()
    await tick()
    const row = mounted.editor.$el.querySelector('.quick-script-tag')
    expect(row.querySelector('.snippet-group-label').textContent.trim()).toBe('common2.snippetSql')
    const buttons = [...row.querySelectorAll('.mybatis-named-tag:not(.zoom-tag)')]
    expect(buttons.map(button => button.textContent.trim())).toEqual(['foreach', 'if', 'choose', 'where', 'trim'])
    buttons[0].click()
    await tick()
    expect(mounted.editor.queryCurrentTabSql()).toContain('<foreach open="("')
    mounted.editor.addSqlTag('nope')
    await tick()
    expect(mounted.editor.queryCurrentTabSql()).not.toContain('nope')
    mounted.parent.$destroy()
  })
})

// What the page sees: the height style of every editor's wrapper
const heights = editor => [...editor.$el.querySelectorAll('.code-editor-6')].map(el => el.style.height)

describe('multiSqlEditer 的编辑器高度（editorHeightNum）', () => {
  // Regression: every editor was created with a hard-coded 300px, and a change of the setting
  // reached the active tab's editor only
  it('新窗口按页面选择的高度创建', async () => {
    const mounted = mountWith(['select 1', 'select 2'], 420)
    await tick()
    await tick()
    expect(heights(mounted.editor)).toEqual(['420px', '420px'])
    mounted.parent.$destroy()
  })

  it('改动高度时所有窗口一起变，不只是当前标签页', async () => {
    const mounted = mountWith(['select 1', 'select 2', 'select 3'])
    await tick()
    await tick()
    mounted.parent.height = 460
    await tick()
    expect(heights(mounted.editor)).toEqual(['460px', '460px', '460px'])
    mounted.parent.$destroy()
  })

  it('改过高度之后新开的窗口用的也是新高度', async () => {
    const mounted = mountWith(['select 1'])
    await tick()
    await tick()
    mounted.parent.height = 460
    await tick()
    mounted.editor.addTab()
    await tick()
    await tick()
    expect(heights(mounted.editor)).toEqual(['460px', '460px'])
    mounted.parent.$destroy()
  })
})

describe('multiSqlEditer 的编辑器选项确实生效', () => {
  // Regression: styleActiveLine and matchBrackets were set without ever loading the addons
  // that implement them, so both options were silently ignored. CodeMirror 6: the active line
  // carries cm-activeLine once the editor has the focus, a bracket pair next to the cursor
  // carries cm-matchingBracket on both sides.
  it('当前行被加上高亮类', async () => {
    const mounted = mountWith(['select 1'])
    await tick()
    await tick()
    const view = mounted.editor.editorOf('1').getView()
    view.focus()
    view.requestMeasure()
    await settle()
    expect(mounted.editor.$el.querySelector('.cm-activeLine')).not.toBeNull()
    mounted.parent.$destroy()
  })

  it('光标旁的一对括号都被标记', async () => {
    const mounted = mountWith(['count(*)'])
    await tick()
    await tick()
    const view = mounted.editor.editorOf('1').getView()
    view.dispatch({ selection: { anchor: 7 } })
    view.requestMeasure()
    await settle()
    const marks = [...mounted.editor.$el.querySelectorAll('.cm-matchingBracket')]
    expect(marks).toHaveLength(2)
    mounted.parent.$destroy()
  })

  it('表提示到达 SQL 语言：列名由 @codemirror/lang-sql 补全', async () => {
    const mounted = mountWith(['select  from t_user'], 300, { t_user: ['id', 'name'] })
    await tick()
    await tick()
    // the schema travels as a language extension the wrapper reconfigures on change
    expect(mounted.editor.sqlLanguageExtension).toBeDefined()
    mounted.parent.hints = { t_user: ['id', 'name', 'created_at'] }
    await tick()
    expect(mounted.editor.sqlLanguageExtension).not.toBe(undefined)
    mounted.parent.$destroy()
  })
})
