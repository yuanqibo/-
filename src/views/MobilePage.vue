<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { User } from '@element-plus/icons-vue'
import { redirectToEcpLogin, usePortalSession } from '../core/auth/portal-session'
import MobileEmployeePage from './MobileEmployeePage.vue'
import MobileManagerPage from './MobileManagerPage.vue'

type MobileView = 'employee' | 'manager'

const { ready, user, errorMessage } = usePortalSession()
const route = useRoute()
const router = useRouter()
const isManager = computed(() => Boolean(user.value?.managerRoleCode))
const activeView = ref<MobileView>('employee')
const landingPath = ref(typeof route.query.from === 'string' ? route.query.from : '')
watch(() => route.query.from, (value) => {
  landingPath.value = typeof value === 'string' ? value : ''
})
const mobileViewStoragePrefix = 'asset-portal:mobile-view:'
const restoredSession = ref('')
const sessionIdentity = computed(() => String(user.value?.externalSubject || user.value?.account || '').trim())

const storedView = (identity: string): MobileView | null => {
  if (typeof window === 'undefined') return null
  try {
    const value = window.sessionStorage.getItem(`${mobileViewStoragePrefix}${identity}`)
    return value === 'employee' || value === 'manager' ? value : null
  } catch {
    return null
  }
}

const selectView = (view: MobileView): void => {
  activeView.value = !isManager.value || view === 'employee' ? 'employee' : 'manager'
  const identity = sessionIdentity.value
  if (!isManager.value || !identity || typeof window === 'undefined') return
  try {
    window.sessionStorage.setItem(`${mobileViewStoragePrefix}${identity}`, activeView.value)
  } catch {
    // The current in-memory selection remains available when WebView storage is blocked.
  }
}

const consumeLandingPath = (): void => {
  if (!landingPath.value) return
  landingPath.value = ''
  void router.replace({ query: {} })
}

watch([ready, sessionIdentity, isManager], ([sessionReady, identity, manager]) => {
  if (!sessionReady || !identity) return
  const sessionKey = `${identity}:${manager ? 'manager' : 'employee'}`
  if (restoredSession.value === sessionKey) return
  restoredSession.value = sessionKey
  activeView.value = manager ? storedView(identity) || 'manager' : 'employee'
}, { immediate: true })
</script>

<template>
  <main v-if="!ready || !user" class="mobile-auth-gate" aria-busy="true" aria-label="正在加载移动资产工作台">
    <template v-if="errorMessage">
      <div class="mobile-auth-gate__mark"><el-icon><User /></el-icon></div>
      <strong>{{ errorMessage }}</strong>
      <span>ECP 登录未完成，请在当前设备重新登录</span>
      <button type="button" class="mobile-auth-gate__login" @click="redirectToEcpLogin">使用 ECP 重新登录</button>
    </template>
  </main>
  <MobileManagerPage v-else-if="isManager && activeView === 'manager'" :user="user" :landing-path="landingPath" @landing-applied="consumeLandingPath" @switch-to-employee="selectView('employee')" />
  <MobileEmployeePage v-else :landing-path="landingPath" @landing-applied="consumeLandingPath" @switch-to-manager="selectView('manager')" />
</template>

<style>
.mobile-auth-gate { min-height: 100dvh; display: grid; place-items: center; align-content: center; gap: 9px; padding: 24px; color: #61748a; text-align: center; background: #f5f7fa; }.mobile-auth-gate strong { color: #24344d; font-size: 16px; }.mobile-auth-gate span { font-size: 12px; }.mobile-auth-gate__mark { width: 50px; height: 50px; margin-bottom: 5px; border-radius: 14px; display: grid; place-items: center; color: #1776b9; background: #eaf5fb; font-size: 24px; }
.mobile-auth-gate__login { margin-top: 8px; min-height: 38px; padding: 0 18px; border: 0; border-radius: 8px; color: #fff; background: #1776b9; font-size: 13px; }
body:has(.mobile-auth-gate) { overflow: auto; background: #f5f7fa; } body:has(.mobile-auth-gate) #app { min-height: 100dvh; }
</style>
