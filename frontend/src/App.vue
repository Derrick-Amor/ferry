<script setup>
import AppHeader from '@/components/AppHeader.vue'
import BackButton from '@/components/BackButton.vue'
import Toast from '@/components/Toast.vue'
import { useRoute } from 'vue-router'
import { computed } from 'vue'
const route = useRoute()
const isAdmin = computed(() => route.path.startsWith('/admin'))
// 极光只出现在首页与登录/注册；其余页面用半透明浅蓝纯色
const AURORA_PATHS = ['/', '/login', '/register']
const showAurora = computed(() => AURORA_PATHS.includes(route.path))
// 顶级页面不需要返回按钮，其余子页面统一显示
const TOP_LEVEL = ['/', '/course', '/job', '/assistant', '/login', '/register', '/forgot']
const showBack = computed(() => !isAdmin.value && !TOP_LEVEL.includes(route.path))
</script>

<template>
  <div class="app" :class="{ 'app--plain': !showAurora }">
    <div v-if="showAurora" class="aurora" aria-hidden="true">
      <span class="aurora-cloth aurora-cloth--white-a"></span>
      <span class="aurora-cloth aurora-cloth--white-b"></span>
      <span class="aurora-cloth aurora-cloth--white-c"></span>
      <span class="aurora-cloth aurora-cloth--white-d"></span>
      <span class="aurora-cloth aurora-cloth--mint"></span>
      <span class="aurora-cloth aurora-cloth--sky"></span>
      <span class="aurora-cloth aurora-cloth--violet"></span>
      <span class="aurora-cloth aurora-cloth--blue"></span>
      <span class="aurora-veil"></span>
    </div>
    <AppHeader v-if="!isAdmin" />
    <BackButton v-if="showBack" />
    <router-view />
    <Toast />
  </div>
</template>
