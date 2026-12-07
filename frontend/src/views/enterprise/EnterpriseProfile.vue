<script setup>
import { reactive, ref, onMounted } from 'vue'
import { my, updateMy } from '@/api/enterprise'
import { toast } from '@/utils/toast'

/** 企业资料（role=3）：招聘方在这里维护对外展示的公司信息。 */
const form = reactive({
  enterpriseName: '', industry: '', scale: '', address: '',
  contactPerson: '', contactPhone: '', description: ''
})
const loading = ref(true)
const saving = ref(false)
const loaded = ref(false)

async function load() {
  loading.value = true
  try {
    const data = await my()
    Object.assign(form, {
      enterpriseName: data.enterpriseName || '',
      industry: data.industry || '',
      scale: data.scale || '',
      address: data.address || '',
      contactPerson: data.contactPerson || '',
      contactPhone: data.contactPhone || '',
      description: data.description || ''
    })
    loaded.value = true
  } catch (e) {
    // 历史企业账号可能没有档案：这里保持空表单，保存时后端会补建
    loaded.value = false
  } finally {
    loading.value = false
  }
}

onMounted(load)

async function submit() {
  if (!form.enterpriseName.trim()) return toast('企业名称不能为空', 'error')
  saving.value = true
  try {
    await updateMy({ ...form, enterpriseName: form.enterpriseName.trim() })
    toast('企业资料已保存', 'success')
    await load()
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="container page">
    <h1 class="font-display page-title">企业资料</h1>
    <p class="sub">这些信息会展示在你发布的职位详情里，请保持准确。</p>

    <div v-if="loading" class="empty">加载中…</div>
    <div v-else class="panel form-card">
      <p v-if="!loaded" class="hint">还没有企业档案，填写并保存后会自动创建。</p>
      <div class="grid two">
        <div class="field">
          <label>企业名称 <span class="req">*</span></label>
          <input class="input" v-model="form.enterpriseName" maxlength="100" />
        </div>
        <div class="field"><label>行业</label><input class="input" v-model="form.industry" maxlength="50" /></div>
        <div class="field"><label>规模</label><input class="input" v-model="form.scale" maxlength="20" placeholder="如 100-499 人" /></div>
        <div class="field"><label>地址</label><input class="input" v-model="form.address" maxlength="255" /></div>
        <div class="field"><label>联系人</label><input class="input" v-model="form.contactPerson" maxlength="50" /></div>
        <div class="field"><label>联系电话</label><input class="input" v-model="form.contactPhone" maxlength="20" /></div>
      </div>
      <div class="field"><label>企业简介</label><textarea class="textarea" rows="5" v-model="form.description" maxlength="1000"></textarea></div>
      <button class="btn btn-primary" :disabled="saving" @click="submit">{{ saving ? '保存中…' : '保存资料' }}</button>
    </div>
  </div>
</template>

<style scoped>
.sub { color: var(--text-dim); margin-top: -10px; margin-bottom: 22px; font-size: 14px; }
.form-card { width: 100%; max-width: 860px; margin: 0 auto; }
.grid.two { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
.req { color: #dc2626; }
.hint { color: var(--text-faint); font-size: 13px; margin-bottom: 14px; }
@media (max-width: 640px) { .grid.two { grid-template-columns: 1fr; } }
</style>
