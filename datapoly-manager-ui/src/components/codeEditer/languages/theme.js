// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { EditorView } from '@codemirror/view'
import { HighlightStyle, syntaxHighlighting } from '@codemirror/language'
import { tags } from '@lezer/highlight'

// The darcula look the CodeMirror 5 editors had, as a CodeMirror 6 theme: the form's 13px and
// 150% line height, so the editor sits in the page like before. The font size is the theme's code-font
// token (src/styles/variables.css), so the editors follow whatever the deployment or an extension UI sets
// there instead of a number of their own.
const darculaColors = EditorView.theme({
  '&': {
    backgroundColor: '#2b2b2b',
    color: '#a9b7c6',
    fontSize: 'var(--dp-font-code, 13px)',
    lineHeight: '150%'
  },
  '.cm-content': {
    caretColor: '#bbbbbb',
    fontFamily: 'Consolas, Monaco, "Courier New", monospace'
  },
  '.cm-cursor, .cm-dropCursor': { borderLeftColor: '#bbbbbb' },
  '&.cm-focused': { outline: 'none' },
  '.cm-gutters': { backgroundColor: '#313335', color: '#606366', border: 'none' },
  '.cm-activeLineGutter': { backgroundColor: '#323232' },
  '.cm-activeLine': { backgroundColor: '#323232' },
  '.cm-selectionBackground, &.cm-focused .cm-selectionBackground, ::selection': { backgroundColor: '#214283' },
  '.cm-selectionMatch': { backgroundColor: '#3b4252' },
  '.cm-matchingBracket': { backgroundColor: '#3b5144', outline: 'none' },
  '.cm-foldPlaceholder': { backgroundColor: 'transparent', border: 'none', color: '#808080' },
  '.cm-tooltip': { backgroundColor: '#3c3f41', color: '#a9b7c6', border: '1px solid #555555' },
  '.cm-tooltip-autocomplete > ul > li[aria-selected]': { backgroundColor: '#214283', color: '#ffffff' },
  '.cm-panels': { backgroundColor: '#3c3f41', color: '#a9b7c6' }
}, { dark: true })

const darculaTokens = HighlightStyle.define([
  { tag: [tags.keyword, tags.atom, tags.bool, tags.null, tags.operatorKeyword], color: '#cc7832', fontWeight: 'bold' },
  { tag: [tags.string, tags.special(tags.string), tags.docString], color: '#6a8759' },
  { tag: [tags.number, tags.integer, tags.float], color: '#6897bb' },
  { tag: [tags.comment, tags.lineComment, tags.blockComment], color: '#808080', fontStyle: 'italic' },
  { tag: [tags.variableName, tags.definition(tags.variableName), tags.propertyName], color: '#a9b7c6' },
  { tag: [tags.typeName, tags.className, tags.namespace], color: '#a9b7c6' },
  { tag: [tags.function(tags.variableName), tags.function(tags.propertyName)], color: '#ffc66d' },
  { tag: [tags.meta, tags.annotation, tags.modifier], color: '#bbb529' },
  { tag: [tags.operator, tags.punctuation, tags.bracket, tags.separator], color: '#a9b7c6' },
  { tag: tags.invalid, color: '#bc3f3c' }
])

export const darcula = [darculaColors, syntaxHighlighting(darculaTokens)]

// The zoomed editor (放大): it leaves its place in the page and covers most of the viewport, with the font a
// quarter larger. The wrapper swaps this in through a Compartment; Escape is the way back.
export const zoomLayout = EditorView.theme({
  '&': {
    position: 'fixed',
    top: '3vh',
    left: '3vw',
    width: '94vw',
    height: '94vh',
    zIndex: '3000',
    fontSize: 'calc(var(--dp-font-code, 13px) * 1.25)',
    boxShadow: '0 12px 48px rgba(0, 0, 0, 0.6)'
  }
}, { dark: true })
