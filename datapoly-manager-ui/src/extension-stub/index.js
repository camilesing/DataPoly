// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
// Compile-time extension fallback: the webpack '@extension' alias resolves here when
// ../../datapoly-extension/front/src is absent, keeping router, i18n and login-page
// assembly no-ops.
export default {
  routes: [],
  // Components rendered below the password login button by src/views/login/index.vue.
  loginExtras: [],
  i18n: {
    'zh-CN': {},
    'en-US': {}
  }
}