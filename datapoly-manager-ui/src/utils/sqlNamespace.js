// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
/**
 * The page's tableHints ({ table: [columns] }) as the schema @codemirror/lang-sql completes from. The
 * shapes agree for a plain table name; a dotted name (schema.table) becomes a namespace the package
 * nests, so `schema.` proposes its tables. A fresh object every time: the editor reconfigures on change.
 */
export function toSqlNamespace (tableHints) {
  const schema = {}
  Object.keys(tableHints || {}).forEach(key => {
    const parts = key.split('.')
    let level = schema
    for (let i = 0; i < parts.length - 1; i++) {
      const part = parts[i]
      if (!level[part] || typeof level[part] !== 'object' || Array.isArray(level[part])) {
        level[part] = {}
      }
      level = level[part]
    }
    level[parts[parts.length - 1]] = Array.isArray(tableHints[key]) ? tableHints[key].slice() : []
  })
  return schema
}
