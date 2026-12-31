// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

/**
 * Read a whole list through its paged endpoint, PAGE_SIZE rows at a time.
 *
 * The list endpoints answer a PageResult ({data, pagination: {page, size, total}}) and clamp a
 * page size to 1000, so the "give me everything" requests that asked for 2^31-1 rows came back
 * with the first 1000 and nothing said so: a module, group or client beyond that line was
 * missing from every dropdown fed this way. This walks the pages instead — page 1 with
 * `size` 50, then the next one, until `page * size` reaches `pagination.total` — and stops
 * early on a page that came back empty, whatever the total says.
 *
 * `request` is the axios instance ($http); `config` carries the endpoint's `url` and its own
 * filter fields in `data` (page and size are added per request). Every request is a POST with a
 * JSON body, which is what all of these endpoints take.
 *
 * Resolves with what a single request resolves with — `{data: {code, message, data}}` — except
 * that `data` holds the rows of every page in order, so a caller reads it exactly like the one
 * request it used to make. A page that is refused is handed on as it came (its code and message,
 * no rows): the rows read before it are dropped rather than shown as if they were the whole list.
 */
export const PAGE_SIZE = 50

export function fetchAllPages (request, config) {
  const rows = []
  const load = page => request({
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    url: config.url,
    data: JSON.stringify(Object.assign({}, config.data, { page: page, size: PAGE_SIZE }))
  }).then(res => {
    const body = (res && res.data) || {}
    if (0 !== body.code) {
      return { data: { code: body.code, message: body.message, data: [] } }
    }
    const pageRows = Array.isArray(body.data) ? body.data : []
    rows.push.apply(rows, pageRows)
    const total = body.pagination && body.pagination.total
    // An answer without a total cannot be counted: a page shorter than the size asked for is its last one
    const last = typeof total === 'number' ? page * PAGE_SIZE >= total : pageRows.length < PAGE_SIZE
    if (pageRows.length === 0 || last) {
      return { data: { code: 0, message: body.message, data: rows } }
    }
    return load(page + 1)
  })
  return load(1)
}
