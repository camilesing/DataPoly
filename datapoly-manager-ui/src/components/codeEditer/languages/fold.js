// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { foldService } from '@codemirror/language'

/**
 * Fold ranges by indentation, for the languages that run on a legacy stream mode (Groovy, the GraphQL SDL):
 * a Lezer grammar hands CodeMirror its foldable nodes, StreamLanguage brings none, so without this the fold
 * gutter basicSetup installs would offer nothing on a long script. A line whose follower is indented deeper
 * folds from its end through the last line of that block — the block ends at the first non-blank line that is
 * indented less than its first line. Blank lines belong to the block they follow.
 */
export function foldByIndentation (state, lineStart) {
  const doc = state.doc
  const line = doc.lineAt(lineStart)
  if (line.number >= doc.lines || !line.text.trim()) {
    return null
  }
  const depth = text => text.length - text.trimStart().length
  const next = doc.line(line.number + 1)
  if (!next.text.trim() || depth(next.text) <= depth(line.text)) {
    return null
  }
  let end = next.number
  for (let number = next.number + 1; number <= doc.lines; number++) {
    const text = doc.line(number).text
    if (text.trim() && depth(text) < depth(next.text)) {
      break
    }
    end = number
  }
  return { from: line.to, to: doc.line(end).to }
}

/** The service as an extension, for the stream languages (languageExtension composes it next to the language). */
export const indentationFolding = foldService.of(foldByIndentation)
