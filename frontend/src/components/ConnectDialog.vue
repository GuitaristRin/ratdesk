<script setup lang="ts">
import { ref } from 'vue'
import { ShieldCheck, X } from 'lucide-vue-next'
import { t } from '../i18n'
import { endpoint, type Device } from '../types'
import type { DeviceBook } from '../useDeviceBook'
import { remoteMessage } from '../remoteErrors'
const props = defineProps<{ book: DeviceBook }>()
const emit = defineEmits<{ connected: [id: string] }>()
const dialog = ref<HTMLDialogElement | null>(null)
const device = ref<Device>()
const password = ref('')
const remember = ref(false)
const relayPassword = ref('')
const fingerprint = ref('')
const failure = ref('')
const waiting = ref(false)
function clear() { remember.value = false; password.value = ''; relayPassword.value = ''; fingerprint.value = ''; failure.value = '' }
function open(item: Device) { if (waiting.value || dialog.value?.open) return; clear(); device.value = item; dialog.value?.showModal() }
function close() { if (waiting.value) return; clear(); dialog.value?.close() }
async function submit() {
  if (waiting.value || !device.value) return
  waiting.value = true; failure.value = ''
  try {
    const response = await props.book.connectCredentials({ password: password.value, relayPassword: relayPassword.value, fingerprint: fingerprint.value, remember: remember.value })
    if (response.ok) {
      const id = device.value.id
      clear()
      dialog.value?.close()
      emit('connected', id)
      return
    }
    if (response.error === 'trust_required' && response.fingerprint) fingerprint.value = response.fingerprint
    else failure.value = remoteMessage(response)
  } finally { waiting.value = false }
}
defineExpose({ open })
</script>
<template>
  <dialog ref="dialog" class="device-dialog connect-dialog" @cancel.prevent="close">
    <form class="editor-form" @submit.prevent="submit">
      <div class="editor-header"><h1>{{ t('connect') }}</h1><button type="button" class="icon-button" :disabled="waiting" :aria-label="t('close')" @click="close"><X :size="17" /></button></div>
      <div v-if="device" class="connect-peer"><strong>{{ device.name }}</strong><span>{{ endpoint(device) }}</span></div>
      <div class="form-fields">
        <div class="field-group"><label for="connect-password">{{ t('password') }}</label><input id="connect-password" v-model="password" type="password" maxlength="128" :placeholder="t('savedPasswordPlaceholder')" autocomplete="off" :disabled="waiting" /></div>
        <div v-if="device?.mode === 'relay'" class="field-group"><label for="connect-relay-password">{{ t('relayPassword') }}</label><input id="connect-relay-password" v-model="relayPassword" type="password" maxlength="128" autocomplete="off" :disabled="waiting" /></div>
        <label class="remember-password"><input v-model="remember" type="checkbox" :disabled="waiting" />{{ t('rememberPassword') }}</label>
      </div>
      <Transition name="page">
        <div v-if="fingerprint" class="trust-card">
          <ShieldCheck :size="20" /><div><strong>{{ t('trustRemote') }}</strong><p>{{ t('trustFingerprint') }}</p><code>{{ fingerprint.match(/.{1,4}/g)?.join(':').toUpperCase() }}</code></div>
        </div>
      </Transition>
      <p v-if="failure" class="remote-error" role="alert">{{ failure }}</p>
      <div class="editor-actions"><button class="button secondary" type="button" :disabled="waiting" @click="close">{{ t('cancel') }}</button>
        <button type="submit" class="button primary" :disabled="waiting">{{ t(waiting ? 'pleaseWait' : fingerprint ? 'trustAndConnect' : 'connect') }}</button></div>
    </form>
  </dialog>
</template>
