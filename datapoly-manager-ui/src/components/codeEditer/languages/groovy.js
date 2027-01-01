// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { StreamLanguage } from '@codemirror/language'
import { groovy } from '@codemirror/legacy-modes/mode/groovy'

/** Groovy highlighting through the legacy stream mode; basicSetup already re-indents on input. */
export function groovyLanguage () {
  return StreamLanguage.define(groovy)
}
