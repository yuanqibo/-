<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { User } from '@element-plus/icons-vue'
import { usePortalSession } from '../core/auth/portal-session'
import MobileEmployeePage from './MobileEmployeePage.vue'
import MobileManagerPage from './MobileManagerPage.vue'

const { ready, user, errorMessage } = usePortalSession()
const isManager = computed(() => Boolean(user.value?.managerRoleCode))
const activeView = ref<'employee' | 'manager'>('employee')

watch([ready, isManager], ([sessionReady, manager]) => {
  if (sessionReady) activeView.value = manager ? 'manager' : 'employee'
}, { immediate: true })
</script>

<template>
  <main v-if="!ready || !user" class="mobile-auth-gate" aria-busy="true">
    <div class="mobile-auth-gate__mark"><el-icon><User /></el-icon></div>
    <strong>{{ errorMessage || '正在通过 ECP 统一认证' }}</strong>
    <span>{{ errorMessage ? '请返回桌面端重新登录' : '认证完成后将进入移动资产工作台' }}</span>
  </main>
  <MobileManagerPage v-else-if="isManager && activeView === 'manager'" :user="user" @switch-to-employee="activeView = 'employee'" />
  <MobileEmployeePage v-else @switch-to-manager="activeView = 'manager'" />
</template>

<style>
.mobile-auth-gate { min-height: 100dvh; display: grid; place-items: center; align-content: center; gap: 9px; padding: 24px; color: #61748a; text-align: center; background: #f6f8fb; }.mobile-auth-gate strong { color: #24344d; font-size: 16px; }.mobile-auth-gate span { font-size: 12px; }.mobile-auth-gate__mark { width: 50px; height: 50px; margin-bottom: 5px; border-radius: 14px; display: grid; place-items: center; color: #1776b9; background: #eaf5fb; font-size: 24px; }
body:has(.mobile-auth-gate) { overflow: auto; background: #f6f8fb; } body:has(.mobile-auth-gate) #app { min-height: 100dvh; }
</style>
