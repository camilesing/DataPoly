// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

/**
 * Where the UI keeps the login state: localStorage, not sessionStorage.
 *
 * A manager session now lasts up to a week (datapoly.security.login-token-ttl-seconds,
 * 7 days by default) and survives a restart of the backend, so the browser copy has to
 * survive closing the tab or the browser — sessionStorage would drop a still-valid
 * session on the way out. The keys live in one list so that a logout clears exactly
 * these and nothing else the origin may store (navigation state such as `activePath`
 * stays where it is).
 */
const AUTH_KEYS = ['token', 'username', 'realname', 'role', 'version']

export function getAuth (key) {
  return window.localStorage.getItem(key)
}

export function setAuth (key, value) {
  window.localStorage.setItem(key, value)
  // The browser's own `storage` event only reaches *other* tabs, so the tab that writes sees
  // nothing: announce the change here as well. A component that reads login state on mount can
  // then pick up a value that lands after it — the version number is fetched after login has
  // already navigated into the app (views/login/index.vue) and the header displays it.
  window.dispatchEvent(new StorageEvent('storage', { key, newValue: value }))
}

export function clearAuth () {
  AUTH_KEYS.forEach(key => window.localStorage.removeItem(key))
}

/**
 * Whether a session is on record. The one judge of "is there a token": the router's login guard,
 * the HTTP layer and main.js all ask here instead of reading the key on their own.
 */
export function hasAuthToken () {
  return !!getAuth('token')
}