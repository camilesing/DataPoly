// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { groovyLanguage } from './groovy.js'
import { sqlLanguage } from './sql.js'
import { graphqlSdlLanguage } from './graphqlSdl.js'
import { indentationFolding } from './fold.js'

/**
 * The language extension of an editor: a name the wrapper takes (sql, graphql, groovy by default), or an
 * extension built already — a SQL editor with its dialect and schema hands over sqlLanguage(...). The two
 * stream languages come with indentation folding (a Lezer grammar such as lang-sql brings its own fold ranges).
 */
export function languageExtension (language) {
  if (typeof language !== 'string') {
    return language
  }
  if (language === 'sql') {
    return sqlLanguage()
  }
  if (language === 'graphql') {
    return [graphqlSdlLanguage(), indentationFolding]
  }
  return [groovyLanguage(), indentationFolding]
}

export { groovyLanguage, sqlLanguage, graphqlSdlLanguage }
