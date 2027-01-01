// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { StreamLanguage } from '@codemirror/language'

/**
 * GraphQL SDL highlighting, ported from the CodeMirror 5 simple mode: keywords, directives, type
 * names, strings and # comments; a triple-quoted @sql block spans lines through the blockstring
 * state. Neither cm6-graphql (which does not know @sql blocks) nor @codemirror/lang-graphql
 * (which does not exist) is pulled in for this.
 */
const graphqlSdl = {
  name: 'graphql-sdl',
  startState: () => ({ phase: 'start' }),
  token (stream, state) {
    if (state.phase === 'blockstring') {
      if (stream.match(/"""/)) {
        state.phase = 'start'
        return 'string'
      }
      // everything up to the next triple quote, a lone quote included
      if (stream.match(/(?:[^"]|"(?!""))+/) || stream.match(/"/)) {
        return 'string'
      }
      stream.next()
      return 'string'
    }
    if (stream.match(/#.*/)) {
      return 'comment'
    }
    if (stream.match(/"""/)) {
      state.phase = 'blockstring'
      return 'string'
    }
    if (stream.match(/"(?:[^"\\]|\\.)*"?/)) {
      return 'string'
    }
    if (stream.match(/\b(type|scalar|directive|enum|input|interface|union|schema|extend|implements|on|query|mutation|subscription|fragment|repeatable)\b/)) {
      return 'keyword'
    }
    if (stream.match(/@[A-Za-z_][\w]*/)) {
      return 'meta'
    }
    if (stream.match(/\b(true|false|null)\b/)) {
      return 'atom'
    }
    if (stream.match(/[A-Z][\w]*/)) {
      return 'typeName'
    }
    if (stream.match(/[a-z_][\w]*(?=\s*:)/)) {
      return 'propertyName'
    }
    if (stream.match(/[{}()[\],!|=]/)) {
      return 'operator'
    }
    stream.next()
    return null
  },
  languageData: {
    commentTokens: { line: '#' }
  }
}

export function graphqlSdlLanguage () {
  return StreamLanguage.define(graphqlSdl)
}
