// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { groovyLanguage } from './groovy.js'
import { sqlLanguage } from './sql.js'
import { graphqlSdlLanguage } from './graphqlSdl.js'

/**
 * The language extension of an editor: a name the wrapper takes (sql, graphql, groovy by default), or an
 * extension built already — a SQL editor with its dialect and schema hands over sqlLanguage(...).
 */
export function languageExtension (language) {
  if (typeof language !== 'string') {
    return language
  }
  if (language === 'sql') {
    return sqlLanguage()
  }
  if (language === 'graphql') {
    return graphqlSdlLanguage()
  }
  return groovyLanguage()
}

export { groovyLanguage, sqlLanguage, graphqlSdlLanguage }
