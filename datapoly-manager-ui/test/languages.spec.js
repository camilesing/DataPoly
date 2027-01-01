// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { EditorState } from '@codemirror/state'
import { foldable, StreamLanguage } from '@codemirror/language'
import { highlightTree, classHighlighter } from '@lezer/highlight'
import { groovy } from '@codemirror/legacy-modes/mode/groovy'
import { sqlLanguage, SQL_DIALECTS } from '../src/components/codeEditer/languages/sql'
import { graphqlSdlLanguage } from '../src/components/codeEditer/languages/graphqlSdl'
import { languageExtension } from '../src/components/codeEditer/languages'

describe('languages: folding a stream language by indentation', () => {
  // the fold range a click in the gutter of the line would collapse: [from, to] as document offsets, or null
  const ranges = text => {
    const state = EditorState.create({ doc: text, extensions: languageExtension('groovy') })
    const range = number => foldable(state, state.doc.line(number).from, state.doc.line(number).to)
    const end = number => state.doc.line(number).to
    return { range, end }
  }

  it('a line whose follower is indented deeper folds through the end of that block, blank lines included', () => {
    const text = [
      'def tx = db.beginTx()',
      'try {',
      '    db.update(\'update t set a = 1\')',
      '',
      '    tx.commit()',
      '} catch (e) {',
      '    tx.rollback()',
      '}',
      'return 1'
    ].join('\n')
    const { range, end } = ranges(text)
    // "try {" folds through "tx.commit()" — the blank line and the indented line — not the closing brace
    expect(range(2)).toEqual({ from: end(2), to: end(5) })
    expect(range(6)).toEqual({ from: end(6), to: end(7) })
    // a line followed by the same indentation, an indented line followed by a blank one, a blank line,
    // the closing brace and the last line: nothing to fold
    expect(range(1)).toBeNull()
    expect(range(3)).toBeNull()
    expect(range(4)).toBeNull()
    expect(range(8)).toBeNull()
    expect(range(9)).toBeNull()
  })

  it('a flat script has no fold ranges, a deeper block runs to the end of the document', () => {
    const flat = ranges('def a = 1\ndef b = 2\nreturn a + b')
    expect(flat.range(1)).toBeNull()
    expect(flat.range(2)).toBeNull()
    const open = ranges('if (ok) {\n    return 1\n    return 2')
    expect(open.range(1)).toEqual({ from: open.end(1), to: open.end(3) })
  })

  it('the GraphQL SDL mode folds by indentation too, and the SQL grammar keeps its own fold ranges', () => {
    const state = EditorState.create({ doc: 'type Query {\n  users(id: Long): [User]\n  name: String\n}', extensions: languageExtension('graphql') })
    const range = number => foldable(state, state.doc.line(number).from, state.doc.line(number).to)
    expect(range(1)).toEqual({ from: state.doc.line(1).to, to: state.doc.line(3).to })
    expect(range(2)).toBeNull()
    // SQL is a Lezer grammar: it folds from its grammar (a statement over several lines), without the service
    const sql = EditorState.create({ doc: 'select a\nfrom t\nwhere a = 1', extensions: languageExtension('sql') })
    expect(foldable(sql, sql.doc.line(1).from, sql.doc.line(1).to)).not.toBeNull()
  })
})

/** Every token of the text with its class-highlighter classes, as [classes, text]. */
function tokensOf (language, text) {
  const tokens = []
  highlightTree(language.parser.parse(text), classHighlighter, (from, to, classes) => {
    tokens.push([classes, text.slice(from, to)])
  })
  return tokens
}

describe('languages: GraphQL SDL stream parser', () => {
  const language = graphqlSdlLanguage()

  it('marks keywords, type names, field names, directives and comments', () => {
    expect(tokensOf(language, 'type Query {\n  users(id: Long): [User]\n  name: String @sql\n} # done')).toEqual(expect.arrayContaining([
      ['tok-keyword', 'type'],
      ['tok-typeName', 'Query'],
      ['tok-operator', '{'],
      ['tok-propertyName', 'id'],
      ['tok-typeName', 'Long'],
      ['tok-typeName', 'User'],
      ['tok-propertyName', 'name'],
      ['tok-typeName', 'String'],
      ['tok-meta', '@sql'],
      ['tok-comment', '# done']
    ]))
  })

  it('keeps a triple-quoted @sql block a string across lines, and closes it', () => {
    const text = '  @sql(sql: """SELECT id FROM t_user WHERE 1 = 1\n    <if test="id != null">AND id = #{id}</if>\n  """)\n  name: String'
    const tokens = tokensOf(language, text)
    const strings = tokens.filter(([classes]) => classes === 'tok-string').map(([, text]) => text)
    // the opening triple quote, the SQL of both lines and the closing one are all string tokens
    // (a token is reported per line, so the newlines are not part of what is joined)
    expect(strings.join('')).toBe('"""SELECT id FROM t_user WHERE 1 = 1    <if test="id != null">AND id = #{id}</if>  """')
    expect(strings.length).toBeGreaterThan(2)
    // after the block the parser is back to the start state: name is a field again
    expect(tokens).toContainEqual(['tok-propertyName', 'name'])
    expect(tokens).toContainEqual(['tok-typeName', 'String'])
  })

  it('treats a one-line string as a string', () => {
    expect(tokensOf(language, 'type User { name: String = "anonymous" }')).toContainEqual(['tok-string', '"anonymous"'])
  })
})

describe('languages: Groovy through the legacy stream mode', () => {
  const language = StreamLanguage.define(groovy)

  it('highlights keywords, strings and comments', () => {
    const tokens = tokensOf(language, "def rows = db.selectAll('select 1') // one\nreturn rows")
    expect(tokens).toContainEqual(['tok-keyword', 'def'])
    expect(tokens).toContainEqual(['tok-keyword', 'return'])
    expect(tokens).toContainEqual(['tok-string', "'select 1'"])
    expect(tokens).toContainEqual(['tok-comment', '// one'])
  })
})

describe('languages: SQL', () => {
  it('defaults to the MySQL dialect and names the dialects the page can pick', () => {
    expect(Object.keys(SQL_DIALECTS).sort()).toEqual(['mssql', 'mysql', 'plsql', 'postgresql', 'standard'])
    const tokens = tokensOf(sqlLanguage().language, 'SELECT id FROM t_user WHERE name = #{name}')
    expect(tokens).toContainEqual(['tok-keyword', 'SELECT'])
    expect(tokens).toContainEqual(['tok-keyword', 'WHERE'])
  })

  it('languageExtension maps the wrapper names: sql and graphql, groovy for anything else', () => {
    expect(languageExtension('sql').constructor).toBe(sqlLanguage().constructor)
    expect(languageExtension('graphql')).toBeDefined()
    expect(languageExtension('groovy')).toBeDefined()
    expect(languageExtension('')).toBeDefined()
  })
})
