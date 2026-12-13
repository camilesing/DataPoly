// The Vue build version to load with the `import` command
// (runtime-only or standalone) has been set in webpack.base.conf with an alias.
import Vue from 'vue'
import App from './App'
import router from './router'
import axios from './assets/axios.js';
import ElementUI from 'element-ui';
import VueI18n from 'vue-i18n'
import messages from './lang'
import extension from '@extension'
import { mergeExtensionI18n } from './lang/merge'
import { setupHttpInterceptors } from './assets/http.js'
import { installPopupGate } from './utils/popupGate'
import { hasAuthToken } from './utils/authStorage'
import { can, isAdmin, refreshPermissions } from './utils/permissions'
import './assets/iconfont/iconfont.css'
import './assets/dbicon/iconfont.css'
import './assets/dbicon/iconfont.js'
import './assets/sysicon/iconfont.css'
import 'element-ui/lib/theme-chalk/index.css';
// Dark re-skin: must load AFTER theme-chalk so overrides win (no !important race)
import './styles/variables.css'
import './styles/element-dark.css'
import './styles/base.css'
import * as echarts from 'echarts'
import VueCodeMirror from 'vue-codemirror'
import 'codemirror/lib/codemirror.css'
import JsonViewer from 'vue-json-viewer'

Vue.use(VueCodeMirror)
Vue.use(ElementUI)
Vue.use(JsonViewer)

// Collapse the popups of a failing burst (e.g. a stale session making every request
// on the page answer 401) into one — see utils/popupGate.js
installPopupGate(Vue)

// Initialize i18n: use browser language or default to Chinese
const browserLang = navigator.language || 'zh-CN'
const defaultLocale = browserLang.startsWith('en') ? 'en-US' : 'zh-CN'

// Read user preference from localStorage
const savedLocale = localStorage.getItem('locale') || defaultLocale

Vue.use(VueI18n)

// Deep-merge UI extension dictionaries into the base messages before the i18n instance
// is created, so extension pages share the same $t() and locale handling. A namespace the
// two share (like `menu`) merges leaf by leaf: entries the extension does not define stay,
// one it defines wins. No-op when the '@extension' entry is the in-repo stub.
mergeExtensionI18n(messages, extension.i18n)

const i18n = new VueI18n({
  locale: savedLocale,
  messages
})

Vue.prototype.$http = axios
Vue.config.productionTip = false
if (process.env.NODE_ENV !== 'production') {
  // Debug builds (npm run build:debug) keep Vue devtools functional.
  Vue.config.devtools = true
}
Vue.prototype.$echarts = echarts

// http interceptors (token/language headers, auth-error redirect, ResultEntity
// error normalization) — extracted to assets/http.js and covered by unit tests.
// The toast goes through Vue.prototype.$message, i.e. the popup gate installed above: the raw
// ElementUI.Message would bypass its de-duplication and stack one toast per failed request.
setupHttpInterceptors(axios, router, message => Vue.prototype.$message.error(message))

// Permission trimming (menu + write buttons) — the single front-side judge lives in
// utils/permissions.js; $can/$isAdmin are thin wrappers so templates read naturally.
// A refresh re-fetches the matrix, so a grant made by an admin applies on next load.
Vue.prototype.$can = can
Vue.prototype.$isAdmin = isAdmin
if (hasAuthToken()) {
  refreshPermissions(axios)
}

/* eslint-disable no-new */
new Vue({
  el: '#app',
  router,
  i18n,
  components: {App},
  template: '<App/>'
})
