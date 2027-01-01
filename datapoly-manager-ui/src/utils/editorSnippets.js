// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

// The snippets of the editors' tag rows. The SQL group is the MyBatis tags every editor that writes SQL text
// offers (the SQL windows, and the db.* XML strings of a Groovy script); the Groovy group is the script editor's
// templates. `name` is the handle the button shows and a caller picks a snippet by, `label` a lang key for the
// button when the name is not the copy, `text` what goes in at the cursor — verbatim, never re-indented.
export const SQL_SNIPPETS = [
  {
    name: 'foreach',
    text: '\n<foreach open="(" close=")" collection="" separator="," item="item" index="index">#{item}</foreach>'
  },
  { name: 'if', text: '\n<if test="" ></if>' },
  { name: 'choose', text: '\n<choose><when test=""></when></choose>' },
  { name: 'where', text: '\n<where></where>' },
  {
    name: 'trim',
    text: '\n<trim prefix="" suffix="" suffixesToOverride="" prefixesToOverride=""></trim>'
  }
]

export const GROOVY_SNIPPETS = [
  {
    name: 'tx',
    label: 'common2.snippetGroovyTx',
    text: [
      'def tx = db.beginTx()',
      'try {',
      "    db.update('update t_account set balance = balance - #{amount} where id = #{id}')",
      '    tx.commit()',
      '} catch (e) {',
      '    tx.rollback()',
      '    throw e',
      '}'
    ].join('\n')
  },
  {
    name: 'http',
    label: 'common2.snippetGroovyHttp',
    text: [
      "def res = http.connect('https://api.example.com/users')",
      "        .param('page', 1)",
      '        .timeout(2000, 5000)',
      '        .get()',
      'return res.body'
    ].join('\n')
  },
  {
    name: 'logJson',
    label: 'common2.snippetGroovyLogJson',
    text: [
      "def payload = json.parse('{\"page\": 1}')",
      "log.info('page {}', payload.page)",
      'return json.stringify([page: payload.page])'
    ].join('\n')
  },
  {
    name: 'page',
    label: 'common2.snippetGroovyPage',
    text: [
      "def rows = db.page('select * from t_user order by id')",
      "return [total: db.selectCount('select id from t_user'), rows: rows]"
    ].join('\n')
  }
]

/** The snippet of a list by name; undefined when there is none — the caller's button does nothing then. */
export function snippetByName (snippets, name) {
  return snippets.find(snippet => snippet.name === name)
}
