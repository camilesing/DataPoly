<template>
  <div class="user-dropdown-wrap">
    <el-dropdown>
      <div class="user-dropdown-photo">
        {{ $t('common.version') }}
        <el-tag size="medium">{{ version }}</el-tag>
        <span class="user-dropdown-text">
          {{ nickname }}({{username}})
          <i class="el-icon-caret-bottom"></i>
        </span>
        <img src="../../assets/user_v2.jpg"
             alt="user" />
      </div>
      <el-dropdown-menu slot="dropdown">
        <el-dropdown-item>
          <router-link to="/user/self">
            <i class="el-icon-s-custom"></i>{{ $t('common.personalInfo') }}
          </router-link>
        </el-dropdown-item>
        <el-dropdown-item divided>
          <a @click="hadleLogout()">
            <i class="el-icon-switch-button"></i>{{ $t('common.logout') }}
          </a>
        </el-dropdown-item>
      </el-dropdown-menu>
    </el-dropdown>
  </div>
</template>

<script>
import { getAuth } from '../../utils/authStorage'
import { logout } from '../../utils/logout'

export default {
  data () {
    return {
      username: "",
      nickname: "",
      version: "1.0.0"
    };
  },
  created () {
    this.username = getAuth("username");
    this.nickname = getAuth("realname");
    this.version = getAuth("version");
  },
  mounted () {
    // The version number usually arrives after this header mounted (login navigates first and
    // fetches it afterwards, see views/login/index.vue): re-read it when it is stored
    window.addEventListener('storage', this.syncVersion)
  },
  beforeDestroy () {
    window.removeEventListener('storage', this.syncVersion)
  },
  methods: {
    syncVersion (event) {
      if (event.key === 'version') {
        this.version = getAuth('version')
      }
    },
    hadleLogout () {
      // The server revokes the session only if the logout request still carries the
      // token; utils/logout.js sends it before the local login state is cleared
      logout(this.$http, this.$router);
    }
  },
  destroyed () {
    window.sessionStorage.setItem("activePath", "/");
  }
};
</script>
<style scoped>
.user-dropdown-wrap {
  height: 60px;
  padding: 10px 0;
  float: right;
  color: var(--dp-text-secondary);
  cursor: pointer;
}

.user-dropdown-wrap .user-dropdown-photo img {
  width: 30px;
  height: 30px;
  vertical-align: middle;
  border-radius: 50%;
  border: 1px solid var(--dp-border-strong);
}

.user-dropdown-wrap .user-dropdown-text {
  transition: color 0.2s ease;
}

.user-dropdown-wrap .user-dropdown-photo:hover .user-dropdown-text {
  color: var(--dp-primary-light);
}
</style>
