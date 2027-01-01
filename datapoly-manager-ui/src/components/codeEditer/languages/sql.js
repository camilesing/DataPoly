// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { sql, MSSQL, MySQL, PLSQL, PostgreSQL, StandardSQL } from '@codemirror/lang-sql'

/** The dialects an API's datasource maps to; MySQL is the default, as text/x-mysql used to be. */
export const SQL_DIALECTS = {
  mysql: MySQL,
  postgresql: PostgreSQL,
  plsql: PLSQL,
  mssql: MSSQL,
  standard: StandardSQL
}

/**
 * `schema` is @codemirror/lang-sql's namespace shape ({ table: [columns] }), which toSqlNamespace
 * builds from the page's tableHints; the table and column completion is the package's own.
 */
export function sqlLanguage (dialect, schema) {
  return sql({ dialect: SQL_DIALECTS[dialect] || MySQL, schema: schema || {} })
}
