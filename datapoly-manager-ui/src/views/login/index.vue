<template>
  <div class="login-container">
    <div class="login-form">
      <div class="logo-section">
        <h1 class="system-title">{{ $t('login.title') }}</h1>
        <p class="system-subtitle">{{ $t('system.welcome') }} DataPoly</p>
      </div>

      <form @submit.prevent="handleLogin"
            class="form-content">
        <div class="input-group">
          <label for="username"
                 class="input-label">{{ $t('login.username') }}</label>
          <input type="text"
                 id="username"
                 v-model="loginForm.username"
                 :placeholder="$t('login.usernamePlaceholder')"
                 class="input-field"
                 :class="{ 'input-error': errors.username }">
          <span class="error-message"
                v-if="errors.username">{{ errors.username }}</span>
        </div>

        <div class="input-group">
          <label for="password"
                 class="input-label">{{ $t('login.password') }}</label>
          <input type="password"
                 id="password"
                 v-model="loginForm.password"
                 :placeholder="$t('login.passwordPlaceholder')"
                 class="input-field"
                 :class="{ 'input-error': errors.password }">
          <span class="error-message"
                v-if="errors.password">{{ errors.password }}</span>
        </div>

        <button type="submit"
                class="login-button"
                :disabled="loading">
          <span v-if="!loading">{{ $t('login.loginBtn') }}</span>
          <span v-if="loading"
                class="loading-text">{{ $t('login.loggingIn') }}</span>
        </button>
      </form>

      <!-- Extension mount point (contract: datapoly-extension/front exports `loginExtras`,
           a component list rendered below the password login button; the in-repo stub keeps
           it empty, so a plain open-source build renders nothing here). -->
      <div class="extension-login"
           v-if="loginExtras.length">
        <component v-for="(extra, index) in loginExtras"
                   :key="index"
                   :is="extra"></component>
      </div>

      <div class="footer-links">
        <p class="copyright">© {{ currentYear }} The DataPoly Authors</p>
      </div>
    </div>
  </div>
</template>

<script>
import extension from '@extension'
import { setAuth } from '@/utils/authStorage'
import { refreshPermissions } from '@/utils/permissions'
import { alertUngated } from '@/utils/popupGate'
import { redirectTarget } from '@/utils/authGuard'

export default {
  name: 'LoginPage',
  data () {
    return {
      loginForm: {
        username: '',
        password: ''
      },
      // Components contributed by the UI extension (e.g. the Feishu login button);
      // empty when the '@extension' entry is the in-repo stub.
      loginExtras: extension.loginExtras || [],
      errors: {},
      loading: false
    }
  },
  computed: {
    currentYear() {
      return new Date().getFullYear();
    }
  },
  created() {
    this.initLocale();
  },
  methods: {
    initLocale() {
      const savedLocale = localStorage.getItem('locale');
      if (savedLocale) {
        this.$i18n.locale = savedLocale;
      } else {
        const browserLang = navigator.language || 'zh-CN';
        const defaultLocale = browserLang.startsWith('en') ? 'en-US' : 'zh-CN';
        this.$i18n.locale = defaultLocale;
        localStorage.setItem('locale', defaultLocale);
      }
    },
    validateForm () {
      this.errors = {}

      if (!this.loginForm.username.trim()) {
        this.errors.username = this.$t('login.usernameRequired')
      }

      if (!this.loginForm.password) {
        this.errors.password = this.$t('login.passwordRequired')
      }

      return Object.keys(this.errors).length === 0
    },
    resetLoading () {
      this.loading = false;
    },
    showMessageBox (msg) {
      // Not this.$alert: it goes through the popup gate, which would swallow a second failed
      // login that answers within 3 seconds of the first box being closed (same text) — the
      // user clicked and nothing happened. A login failure has to be reported every time.
      alertUngated(msg, this.$t('common.error'), {
        type: 'error',
        confirmButtonText: this.$t('common.confirm')
      });
    },
    handleLogin () {
      if (!this.validateForm()) {
        return
      }
      this.loading = true
      this.$http({
        method: 'POST',
        url: '/user/login',
        data: {
          username: this.loginForm.username,
          password: this.loginForm.password
        },
      }).then(res => {
        if (0 === res.data.code) {
          setAuth('token', res.data.data.accessToken);
          setAuth('username', this.loginForm.username);
          setAuth('realname', res.data.data.realName);
          setAuth('role', res.data.data.role || '');
          // 拉取自己的有效权限矩阵，进入后菜单/按钮按它裁剪（utils/permissions.js 唯一判据）
          refreshPermissions(this.$http);
          // Entering the app depends on the login alone. The version request only supplies the
          // number shown in the header, so it neither holds up nor cancels the navigation —
          // a failed one used to leave a signed-in user on the login page
          this.$message(this.$t('login.loginSuccess'));
          // Back to where the visitor was sent away from (the router's guard and the 401 handling
          // name that page in ?redirect=), the dashboard otherwise. Only a path of this app is
          // followed. replace, so that 后退 from there does not land on the login page again.
          this.$router.replace({ path: redirectTarget(this.$route.query) }).catch(() => {
            // the navigation itself failed and this page is still showing: unlock the button
            this.resetLoading();
          });
          this.$http.get("/datapoly/manager/api/v1/health/version").then(
            res => {
              if (0 === res.data.code) {
                setAuth('version', res.data.data);
              } else if (res.data.message) {
                this.$message(res.data.message);
              }
            }
          ).catch(() => {
            // no version number is a display problem only, the session is already valid
          });
        } else {
          this.showMessageBox(this.$t('login.loginError') + res.data.message);
          this.resetLoading();
        }
      }).catch(error => {
        this.resetLoading();
        this.showMessageBox(this.$t('login.loginError') + ((error && error.message) || this.$t('login.connectionFailed')));
      })
    }
  }
}
</script>

<style scoped>
.login-container {
  min-height: 100vh;
  background: linear-gradient(135deg, #0f172a 0%, #1e293b 50%, #334155 100%);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
}

.login-form {
  background: rgba(15, 23, 42, 0.95);
  backdrop-filter: blur(10px);
  border-radius: 12px;
  box-shadow: 0 15px 35px rgba(0, 0, 0, 0.3);
  width: 100%;
  max-width: 420px;
  padding: 40px;
  position: relative;
  overflow: hidden;
  border: 1px solid rgba(59, 130, 246, 0.2);
}

.login-form::before {
  content: "";
  position: absolute;
  top: -50%;
  left: -50%;
  right: -50%;
  bottom: -50%;
  background: linear-gradient(
    45deg,
    transparent,
    rgba(59, 130, 246, 0.1),
    transparent
  );
  transform: rotate(45deg);
  z-index: 0;
}

.form-content {
  position: relative;
  z-index: 1;
}

.logo-section {
  text-align: center;
  margin-bottom: 30px;
}

.system-title {
  color: var(--dp-text-primary);
  font-size: 28px;
  font-weight: 600;
  margin: 0 0 8px 0;
  background: linear-gradient(135deg, var(--dp-primary) 0%, var(--dp-primary-light) 100%);
  -webkit-background-clip: text;
  -webkit-text-fill-color: transparent;
  background-clip: text;
}

.system-subtitle {
  color: var(--dp-text-secondary);
  font-size: 14px;
  margin: 0;
}

.input-group {
  margin-bottom: 20px;
}

.input-label {
  display: block;
  margin-bottom: 8px;
  color: var(--dp-text-primary);
  font-weight: 500;
  font-size: 14px;
}

.input-field {
  width: 90%;
  padding: 12px 16px;
  border: 2px solid #334155;
  border-radius: 8px;
  font-size: 16px;
  transition: all 0.3s ease;
  background: #1e293b;
  outline: none;
  color: #f1f5f9;
}

.input-field:focus {
  border-color: var(--dp-primary);
  background: #0f172a;
  box-shadow: 0 0 0 3px rgba(59, 130, 246, 0.2);
}

.input-field:hover {
  border-color: #475569;
}

.input-field::placeholder {
  color: var(--dp-text-muted);
}

.input-error {
  border-color: #ef4444 !important;
  background: #1a0f0f;
}

.error-message {
  color: #ef4444;
  font-size: 12px;
  margin-top: 4px;
  display: block;
}

.checkbox-label {
  display: flex;
  align-items: center;
  cursor: pointer;
  color: var(--dp-text-secondary);
}

.checkbox-input {
  display: none;
}

.checkbox-custom {
  width: 18px;
  height: 18px;
  border: 2px solid #475569;
  border-radius: 4px;
  margin-right: 8px;
  position: relative;
  transition: all 0.3s ease;
  background: #1e293b;
}

.checkbox-input:checked + .checkbox-custom {
  background: var(--dp-primary);
  border-color: var(--dp-primary);
}

.checkbox-input:checked + .checkbox-custom::after {
  content: "✓";
  position: absolute;
  color: white;
  font-size: 12px;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
}

.forgot-link {
  color: var(--dp-primary);
  text-decoration: none;
  transition: color 0.3s ease;
}

.forgot-link:hover {
  color: var(--dp-primary-light);
  text-decoration: underline;
}

.login-button {
  width: 100%;
  padding: 14px;
  background: var(--dp-gradient);
  color: white;
  border: none;
  border-radius: 8px;
  font-size: 16px;
  font-weight: 500;
  cursor: pointer;
  transition: box-shadow 0.2s, transform 0.2s;
  position: relative;
  overflow: hidden;
}

.login-button:hover:not(:disabled) {
  transform: translateY(-2px);
  box-shadow: var(--dp-glow-primary);
}

.login-button:disabled {
  opacity: 0.7;
  cursor: not-allowed;
  transform: none;
}

.loading-text {
  display: inline-block;
  animation: pulse 1.5s ease-in-out infinite;
}

@keyframes pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.7;
  }
}

.extension-login {
  position: relative;
  z-index: 1;
  margin-top: 24px;
  padding-top: 20px;
  border-top: 1px solid var(--dp-border);
  text-align: center;
}

.footer-links {
  text-align: center;
  margin-top: 30px;
  padding-top: 20px;
  border-top: 1px solid var(--dp-border);
}

.copyright {
  color: var(--dp-text-muted);
  font-size: 12px;
  margin: 0;
}

/* Responsive design */
@media (max-width: 480px) {
  .login-form {
    padding: 30px 20px;
    margin: 10px;
  }

  .system-title {
    font-size: 24px;
  }

  .remember-section {
    flex-direction: column;
    align-items: flex-start;
    gap: 10px;
  }

  .forgot-link {
    margin-left: 0;
  }
}

/* Dark mode adaptation (kept consistent) */
@media (prefers-color-scheme: dark) {
  .login-container {
    background: linear-gradient(135deg, #0f172a 0%, #1e293b 50%, #334155 100%);
  }

  .login-form {
    background: rgba(15, 23, 42, 0.95);
  }
}
</style>