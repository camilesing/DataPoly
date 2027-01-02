// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
import { describe, it, expect } from 'vitest'
import { loadViewOptions } from './helpers/sfcScript'

const common = loadViewOptions('../../src/views/interface/common.vue')

describe('the interface content type dropdown', () => {
  it('offers multipart/form-data beside the form and JSON bodies (F3: the files reach the script through req.getFile)', () => {
    const data = common.data.call({ $t: key => key })
    expect(data.contentTypes).toEqual(['application/x-www-form-urlencoded', 'application/json', 'multipart/form-data'])
  })
})
