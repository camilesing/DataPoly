import Vue from 'vue'
import Router from 'vue-router'
import extension from '@extension'
import { installAuthGuard } from '@/utils/authGuard'

Vue.use(Router);

/////////////////////////////////////////////////////////////////////////
// Route configuration
// Menu names use menu.xxx keys, translated via $t() in layout.vue
/////////////////////////////////////////////////////////////////////////
const constantRouter = new Router({
  routes: [
    {
      path: '/',
      name: 'menu.dashboard',
      component: () => import('@/views/layout'),
      redirect: '/dashboard',
      children: [
        {
          path: '/dashboard',
          name: 'menu.overview',
          icon: "el-icon-menu",
          component: () => import('@/views/dashboard/index')
        },
        {
          path: '/interface',
          name: 'menu.interface',
          icon: "el-icon-edit-outline",
          component: () => import('@/views/interface/index'),
          // A folder has no page of its own: opening it (e.g. through the breadcrumb's parent)
          // used to leave the main area blank
          redirect: '/interface/module',
          children: [
            {
              path: '/interface/module',
              name: 'menu.moduleConfig',
              icon: "el-icon-folder",
              component: () => import('@/views/interface/module'),
            },
            {
              path: '/interface/list',
              name: 'menu.interfaceConfig',
              icon: "el-icon-refrigerator",
              component: () => import('@/views/interface/list'),
            },
            {
              path: '/interface/function',
              name: 'menu.scriptFunction',
              icon: "el-icon-s-opportunity",
              component: () => import('@/views/function/list'),
            },
            {
              path: '/interface/template',
              name: 'menu.scriptTemplate',
              icon: "el-icon-s-grid",
              component: () => import('@/views/template/list'),
            },
            {
              path: '/service/search',
              name: 'menu.onlineInterface',
              icon: "el-icon-lightning",
              component: () => import('@/views/service/search')
            }
          ]
        },
        {
          path: '/datasource',
          name: 'menu.datasource',
          icon: "el-icon-coin",
          component: () => import('@/views/datasource/index'),
          redirect: '/datasource/driver',
          children: [
            {
              path: '/datasource/driver',
              name: 'menu.driverConfig',
              icon: "el-icon-help",
              component: () => import('@/views/datasource/driver'),
            },
            {
              path: '/datasource/list',
              name: 'menu.connectionManage',
              icon: "el-icon-bank-card",
              component: () => import('@/views/datasource/list')
            }
          ]
        },
        {
          path: '/setting',
          name: 'menu.setting',
          icon: "el-icon-s-tools",
          component: () => import('@/views/setting/index'),
          redirect: '/setting/group',
          children: [
            {
              path: '/setting/group',
              name: 'menu.authGroup',
              icon: "el-icon-tickets",
              component: () => import('@/views/setting/group'),
            },
            {
              path: '/setting/client',
              name: 'menu.clientApp',
              icon: "el-icon-pie-chart",
              component: () => import('@/views/setting/client')
            },
            {
              path: '/setting/firewall',
              name: 'menu.accessControl',
              icon: "el-icon-notebook-2",
              component: () => import('@/views/setting/firewall')
            },
            {
              path: '/setting/alarm',
              name: 'menu.alarmConfig',
              icon: "el-icon-message-solid",
              component: () => import('@/views/setting/alarm')
            },
            {
              path: '/setting/topology',
              name: 'menu.topology',
              icon: "el-icon-link",
              component: () => import('@/views/setting/topology')
            },
            {
              path: '/setting/url',
              name: 'menu.serviceUrl',
              icon: "el-icon-position",
              component: () => import('@/views/setting/url')
            },
            {
              path: '/mcp/client',
              name: 'menu.tokenConfig',
              icon: "el-icon-s-platform",
              component: () => import('@/views/mcp/client')
            },
            {
              path: '/mcp/tool',
              name: 'menu.toolConfig',
              icon: "el-icon-setting",
              component: () => import('@/views/mcp/tool')
            }
          ]
        },
        {
          path: '/aboutme',
          name: 'menu.about',
          icon: "el-icon-s-custom",
          component: () => import('@/views/aboutme/readme')
        },
        {
          // Admin-only console: the menu hides it for USER (ADMIN_ONLY_ROUTES in
          // utils/menuVisibility.js), and the
          // backend answers 403 for non-admin callers regardless — hidden:false on purpose
          path: '/user/manage',
          name: 'menu.user',
          icon: "el-icon-user",
          component: () => import('@/views/user/manage')
        },
        {
          path: '/user/self',
          name: 'menu.personal',
          hidden: true,
          component: () => import('@/views/user/self')
        },
        {
          path: '/interface/create',
          name: 'menu.createInterface',
          hidden: true,
          component: () => import('@/views/interface/create')
        },
        {
          path: '/interface/update',
          name: 'menu.updateInterface',
          hidden: true,
          component: () => import('@/views/interface/update')
        },
        {
          path: '/interface/detail',
          name: 'menu.viewInterface',
          hidden: true,
          component: () => import('@/views/interface/detail')
        },
        {
          path: '/interface/function/detail',
          name: 'menu.scriptFunctionDetail',
          hidden: true,
          component: () => import('@/views/function/detail')
        },
        {
          path: '/interface/template/detail',
          name: 'menu.scriptTemplateDetail',
          hidden: true,
          component: () => import('@/views/template/detail')
        },
        {
          path: '/service/detail',
          name: 'menu.interfaceDetail',
          hidden: true,
          component: () => import('@/views/service/detail')
        },
        // Pages provided by the local UI extension (datapoly-extension/front/src);
        // the '@extension' entry is an empty stub when the directory is absent.
        ...extension.routes
      ],
    },

    {
      path: '/login',
      name: 'menu.login',
      component: () => import('@/views/login')
    },

    // catch-all: unknown URLs previously rendered a blank page
    {
      path: '*',
      redirect: '/dashboard'
    }
  ]
});

// Nobody gets past the login page without a session. The guard runs before a route's component is
// so much as resolved, so the layout never mounts — and never fires its requests — for an
// anonymous visitor (utils/authGuard.js).
installAuthGuard(constantRouter);

export default constantRouter;
