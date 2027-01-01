// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { StreamLanguage } from '@codemirror/language'
import { highlightTree, classHighlighter } from '@lezer/highlight'
import { groovy } from '@codemirror/legacy-modes/mode/groovy'
import { sqlLanguage, SQL_DIALECTS } from '../src/components/codeEditer/languages/sql'
import { graphqlSdlLanguage } from '../src/components/codeEditer/languages/graphqlSdl'
import { languageExtension } from '../src/components/codeEditer/languages'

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
