<template>
  <div class="aside-container">
    <el-row class="tac">
      <el-col :span="24">
        <!-- Left navigation -->
        <el-menu
          :router="true"
          unique-opened
          @open="handleOpen"
          @close="handleClose"
          :collapse="collapsed"
          :default-active="initActivePath"
        >
          <!-- Loop over routes, delegating each to the child component -->
          <asideBarItem v-for="router in routers" :router="router" v-if="showBarItem(router)" @setActivePath='setActivePath' :key="router.path"></asideBarItem>
        </el-menu>
      </el-col>
    </el-row>
  </div>
</template>
 
<script>
import asideBarItem from "@/components/asideBar/asideBarItem";
// The one judge of what belongs in the menu (utils/menuVisibility.js): it is asked here for the
// first level and, by asideBarItem, for every nested level
import { showBarItem } from "@/utils/menuVisibility";

export default {
  name: "asideBar",
  components: {
    asideBarItem
  },
  data() {
    return {
      collapsed:false,
      initActivePath:'/dashboard'
    };
  },
  computed: {
    routers() {
      //console.log(this.$router.options);
      // Route list from $router.options
      return this.$router.options.routes[0].children;
    },
  },
  watch: {},
  methods: {
    showBarItem,
    handleOpen(key, keyPath) {
      //console.log(key, keyPath, 'handleOpen');
    },
    handleClose(key, keyPath) {
      //console.log(key, keyPath, 'handleClose');
    },
    updateCollapse(collapse){
      this.collapsed=collapse;
      //console.log("=========="+this.isCollapse);
    },
    setActivePath(path){
      this.initActivePath=path;
      window.sessionStorage.setItem("activePath", path);
      //console.log("update active path "+this.initActivePath);
    },
    getActivePath(){
      return window.sessionStorage.getItem("activePath");
    }
  },
  created() {
    this.initActivePath = this.getActivePath();
    //console.log("init active path "+this.initActivePath);
  },
  mounted() {
    // console.log(this.$router.options.routes[1])
  }
};
</script>
 
 <style scoped>
.aside-container {
  padding-top: 2px;
}

.el-menu {
  padding: 0;
  border-right: none;
}

</style>