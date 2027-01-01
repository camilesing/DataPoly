// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { SQL_SNIPPETS, GROOVY_SNIPPETS, snippetByName } from '../src/utils/editorSnippets'

// The tag rows of the two editors: what each button inserts, and the handles the editors pick by
describe('editor snippets', () => {
  it('the SQL group is the five MyBatis tags, each a complete tag at the cursor', () => {
    expect(SQL_SNIPPETS.map(snippet => snippet.name)).toEqual(['foreach', 'if', 'choose', 'where', 'trim'])
    SQL_SNIPPETS.forEach(snippet => {
      expect(snippet.text.startsWith('\n<')).toBe(true)
      expect(snippet.text.trim().endsWith('>')).toBe(true)
    })
    expect(snippetByName(SQL_SNIPPETS, 'where').text).toBe('\n<where></where>')
    expect(snippetByName(SQL_SNIPPETS, 'nope')).toBeUndefined()
  })

  // Regression: the row is what an author clicks to get a working template; each one names the modules it needs
  it('the Groovy group is the transaction, an http call, log/json and a paged query', () => {
    expect(GROOVY_SNIPPETS.map(snippet => snippet.name)).toEqual(['tx', 'http', 'logJson', 'page'])
    GROOVY_SNIPPETS.forEach(snippet => expect(snippet.label).toMatch(/^common2\.snippetGroovy/))
    const tx = snippetByName(GROOVY_SNIPPETS, 'tx').text
    expect(tx).toContain('db.beginTx()')
    expect(tx).toContain('tx.commit()')
    expect(tx).toContain('tx.rollback()')
    const http = snippetByName(GROOVY_SNIPPETS, 'http').text
    expect(http).toContain('http.connect(')
    expect(http).toContain('.timeout(')
    expect(http).toContain('def res = ')
    expect(http).not.toMatch(/^ResponseEntity/m)
    const logJson = snippetByName(GROOVY_SNIPPETS, 'logJson').text
    expect(logJson).toContain('json.parse(')
    expect(logJson).toContain('json.stringify(')
    expect(logJson).toContain('log.info(')
    const page = snippetByName(GROOVY_SNIPPETS, 'page').text
    expect(page).toContain('db.page(')
    expect(page).toContain('db.selectCount(')
  })
})
