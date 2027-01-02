// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE

// 菜单项 → 权限模块（PermissionModule）：无读取权限的模块整项隐藏。
// 未列出的路由（仪表盘、关于、个人中心）对任何登录者可见；用户管理只看 ADMIN。
//
// 判据只有这一份：asideBar 用它筛第一层，asideBarItem 用同一个 showBarItem 筛嵌套层——
// 嵌套路由（例如 UI 扩展带来的）只要 hidden 或无读取权限，同样进不了菜单。
import { can, isAdmin } from './permissions'

const ROUTE_MODULES = {
  "/interface/module": "API_MODULE",
  "/interface/list": "API",
  "/service/search": "API",
  "/datasource/driver": "DATASOURCE",
  "/datasource/list": "DATASOURCE",
  "/setting/group": "API_GROUP",
  "/setting/client": "APP_CLIENT",
  "/setting/firewall": "FIREWALL",
  "/setting/alarm": "ALARM",
  "/setting/topology": "NODE",
  "/setting/url": "NODE",
  "/mcp/client": "MCP_CLIENT",
  "/mcp/tool": "MCP_TOOL",
  "/interface/function": "SCRIPT_FUNCTION",
  "/interface/template": "SCRIPT_FUNCTION"
};
const ADMIN_ONLY_ROUTES = ["/user/manage"];

function routeAllowed(route){
  if(ADMIN_ONLY_ROUTES.indexOf(route.path) !== -1){
    return isAdmin();
  }
  const module = ROUTE_MODULES[route.path];
  return module ? can(module, "R") : true;
}

/** Whether one route record (a leaf or a folder) belongs in the menu for the current user. */
export function showBarItem(router){
  if(router.hidden){
    return false
  }
  if(ADMIN_ONLY_ROUTES.indexOf(router.path) !== -1){
    return isAdmin();
  }
  const module = ROUTE_MODULES[router.path];
  if(module){
    return can(module, "R");
  }
  // A folder entry (e.g. /interface, /setting) stays as long as one child is visible
  if(router.children && router.children.length){
    return router.children.some(child => !child.hidden && routeAllowed(child));
  }
  return true;
}
