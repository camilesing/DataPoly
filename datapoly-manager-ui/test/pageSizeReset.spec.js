// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect, vi } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'

const pages = {
  'the app clients': loadViewOptions('../../src/views/setting/client.vue').methods,
  'the admin user list': loadViewOptions('../../src/views/user/manage.vue').methods
}

// Regression: both handlers kept the page the user happened to stand on. With the smaller
// size that page can lie beyond the last row, and the table came back empty
describe('a new page size starts again from page 1', () => {
  Object.keys(pages).forEach(name => {
    it(name, () => {
      const page = { currentPage: 7, pageSize: 10, loadData: vi.fn() }

      pages[name].handleSizeChange.call(page, 40)

      expect(page.currentPage).toBe(1)
      expect(page.pageSize).toBe(40)
      expect(page.loadData).toHaveBeenCalledTimes(1)
    })
  })
})
