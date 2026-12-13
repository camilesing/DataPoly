<template>
  <div class="asideBarItem-container">
    <!-- Render recursively if it has children -->
    <el-submenu :index="router.path" v-if="hasChildrenAndShow(router)">
      <template slot="title">
      <i :class="router.icon"></i>
      <span slot="title">{{ $t(router.name) }}</span>
      </template>
      <!-- Render child menus recursively, through the same filter as the first level
           (utils/menuVisibility.js): a nested route that is hidden or not allowed never enters
           the menu -->
      <asideBarItem v-for="child in visibleChildren" :key="child.path" :router="child" @setActivePath="saveActivePath"></asideBarItem>
    </el-submenu>
    <!-- Otherwise render as a single-level menu item -->
    <el-menu-item v-else :key="router.path" :index="router.path" @click="saveActivePath(router.path)">
       <i :class="router.icon"></i>
       <span>{{ $t(router.name) }}</span>
    </el-menu-item>
  </div>
</template>

<script>
import { showBarItem } from "@/utils/menuVisibility"

export default {
  name: "asideBarItem",
  props: {
    router: {
      type: Object
    },
  },
  components: {},
  data() {
    return {
    };
  },
  computed: {
    // The first level is filtered by asideBar before it reaches this component; the nested levels
    // go through the very same filter here
    visibleChildren() {
      return (this.router.children || []).filter(showBarItem)
    }
  },
  watch: {},
  methods: {
    hasChildrenAndShow(router){
      if(router.hidden){
        return false
      }

      return router.hasOwnProperty('children');
    },
    saveActivePath(path) {
      //alert(path);
      this.$emit('setActivePath',path);
    },
  },
  created() {
  },
  mounted() {}
};
</script>

<style scoped>
/* Hide label text */
.el-menu--collapse .asideBarItem-container span{
  display: none;
}
/* Hide the arrow icon */
.el-menu--collapse .asideBarItem-container .el-submenu__title .el-submenu__icon-arrow{
  display: none;
}

</style>
