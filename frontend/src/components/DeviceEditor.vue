<script setup lang="ts">
import { computed, nextTick, reactive, ref } from 'vue'
import { X } from 'lucide-vue-next'
import SettingSwitch from './SettingSwitch.vue'
import { t, vLocaleText, type MessageKey } from '../i18n'
import type { Device, DeviceDraft } from '../types'

const props = defineProps<{ desktop: boolean; busy: boolean; save: (id: string, draft: DeviceDraft) => Promise<MessageKey | null> }>()
const dialog = ref<HTMLDialogElement | null>(null)
const editingId = ref('')
const formError = ref<MessageKey | null>(null)
const newDraft = (): DeviceDraft => ({ name: '', platform: 'windows', mode: 'direct', host: '', port: 47777, relay: '', ident: '', online: props.desktop ? null : true })
const draft = reactive<DeviceDraft>(newDraft())
const originalEndpoint = ref('')
const targetKey = (value: DeviceDraft) => value.mode === 'direct'
  ? JSON.stringify([value.mode, value.host.trim(), value.port])
  : JSON.stringify([value.mode, value.relay.trim(), value.ident.trim().toUpperCase()])
const changedTarget = computed(() => props.desktop && !!editingId.value && originalEndpoint.value !== targetKey(draft))
async function open(device?: Device) {
  editingId.value = device?.id ?? ''
  Object.assign(draft, device ? { ...device } : newDraft())
  originalEndpoint.value = targetKey(draft)
  formError.value = null
  await nextTick()
  dialog.value?.showModal()
}
function close() { dialog.value?.close(); formError.value = null }
async function submit() {
  if (props.busy) return
  const value: DeviceDraft = { name: draft.name, platform: draft.platform, mode: draft.mode, host: draft.host,
    port: draft.port, relay: draft.relay, ident: draft.ident, online: draft.online }
  const result = await props.save(editingId.value, value)
  if (result) formError.value = result
  else close()
}
defineExpose({ open })
</script>
<template>
  <Teleport to="body">
    <dialog ref="dialog" class="device-dialog" :aria-label="t(editingId ? 'edit' : 'add')" @close="formError = null">
      <form class="editor-form" @submit.prevent="submit">
        <header class="editor-header"><h1 v-locale-text>{{ t(editingId ? 'edit' : 'add') }}</h1><button type="button" class="icon-button" :aria-label="t('close')" @click="close"><X :size="18" /></button></header>
        <div class="form-fields">
          <div class="field-group"><label for="device-name" v-locale-text>{{ t('name') }}</label><input id="device-name" v-model="draft.name" :placeholder="t('namePlaceholder')" required maxlength="64" autofocus /></div>
          <div class="field-group"><label for="device-mode" v-locale-text>{{ t('mode') }}</label><select id="device-mode" v-model="draft.mode"><option value="direct">{{ t('direct') }}</option><option value="relay">{{ t('relay') }}</option></select></div>
          <div class="delay-reveal" :class="{ expanded: draft.mode === 'direct' }" :inert="draft.mode !== 'direct'">
            <div class="delay-content"><div class="field-pair">
              <div class="field-group"><label for="device-host" v-locale-text>{{ t('host') }}</label><input id="device-host" v-model="draft.host" required :disabled="draft.mode !== 'direct'" :placeholder="t('hostPlaceholder')" maxlength="200" spellcheck="false" /></div>
              <div class="field-group port-group"><label for="device-port" v-locale-text>{{ t('port') }}</label><input id="device-port" v-model.number="draft.port" type="number" min="1" max="65535" :disabled="draft.mode !== 'direct'" required /></div>
            </div></div>
          </div>
          <div class="delay-reveal" :class="{ expanded: draft.mode === 'relay' }" :inert="draft.mode !== 'relay'">
            <div class="delay-content">
              <div class="field-group"><label for="device-relay" v-locale-text>{{ t('relayServer') }}</label><input id="device-relay" v-model="draft.relay" required :disabled="draft.mode !== 'relay'" :placeholder="t('relayPlaceholder')" maxlength="200" spellcheck="false" /></div>
              <div class="field-group"><label for="device-ident" v-locale-text>{{ t('targetId') }}</label><input id="device-ident" v-model="draft.ident" required :disabled="draft.mode !== 'relay'" :placeholder="t('idPlaceholder')" maxlength="80" spellcheck="false" /></div>
            </div>
          </div>
          <div class="field-group"><label for="device-platform" v-locale-text>{{ t('platform') }}</label><select id="device-platform" v-model="draft.platform"><option value="windows">Windows</option><option value="linux">Linux</option><option value="other">{{ t('other') }}</option></select></div>
          <div v-if="!desktop" class="setting-row editor-toggle"><span v-locale-text>{{ t('simulatedOnline') }}</span><SettingSwitch :model-value="!!draft.online" :label="t('simulatedOnline')" @update:model-value="draft.online = $event" /></div>
        </div>
        <p v-if="changedTarget" class="page-note" v-locale-text>{{ t('desktopEditNote') }}</p>
        <p v-if="formError" class="error-note" role="alert">{{ t(formError) }}</p>
        <div class="editor-actions"><button type="button" class="button secondary" @click="close">{{ t('cancel') }}</button><button type="submit" class="button primary" :disabled="busy">{{ t('save') }}</button></div>
      </form>
    </dialog>
  </Teleport>
</template>
