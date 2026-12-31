// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

// 从 main.js 抽出的扩展 i18n 深合并逻辑（行为不变，供单测覆盖）：
// 在创建 i18n 实例前把 UI 扩展词条深合并进宿主 messages，扩展页共享同一个
// $t() 与 locale 处理。宿主与扩展共有的命名空间（如 `menu`）按叶子合并：扩展没有的
// 宿主词条保留，扩展给出了同名叶子值的则以扩展为准（扩展可改写宿主文案）。
// '@extension' 入口指向仓库内 stub 时为 no-op。
export function mergeExtensionI18n (target, ext) {
  Object.keys(ext || {}).forEach(locale => {
    deepMerge(target[locale] || (target[locale] = {}), ext[locale] || {})
  })
}

export function deepMerge (target, source) {
  Object.keys(source).forEach(key => {
    const value = source[key]
    if (value && typeof value === 'object' && !Array.isArray(value)
      && target[key] && typeof target[key] === 'object') {
      deepMerge(target[key], value)
    } else {
      target[key] = value
    }
  })
}
