<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ChevronDown, Eye, EyeOff } from 'lucide-vue-next'
import { useMotionValue } from 'motion-v'
import CopyButton from './CopyButton.vue'
import DockToggle from './DockToggle.vue'
import SettingSwitch from './SettingSwitch.vue'
import { t, vLocaleText, type MessageKey } from '../i18n'
import type { DeviceBook } from '../useDeviceBook'
const props = defineProps<{ book: DeviceBook }>()
const { desktop, shareAvailable, shareReady, shareBusy, sharing, shareRunning, sharePort, shareRelay, shareRelayHost, shareRelayPassword, shareCustomPassword, toggleShare, error } = props.book
const mouseX = useMotionValue(Infinity)
const reveal = ref(false)
const revealRevision = ref(0)
function toggleReveal() { reveal.value = !reveal.value; revealRevision.value++ }
const addressesExpanded = ref(false)
const addresses = computed(() => sharing.value.addresses?.length
  ? sharing.value.addresses : (sharing.value.ips || []).map(ip => ({ ip, name: '', description: '' })))
const primary = computed(() => addresses.value[0])
const others = computed(() => addresses.value.slice(1))
const relayLabel = computed(() => sharing.value.relayEnabled === false ? t('relayNotEnabled') :
  t(sharing.value.relayState === 'ready' ? 'relayRegistered' : sharing.value.relayState === 'offline' ? 'relayOffline' : 'relayConnecting'))
const activityLabel = computed(() => {
  const state = sharing.value
  if (!desktop || !state.running || state.lastEvent === undefined) return ''
  const messages: Record<string, MessageKey> = {
    auth_failed: 'shareAuthFailed', version_mismatch: 'shareVersionMismatch', auth_locked: 'shareAuthLocked',
  }
  const failure = messages[state.lastEvent]
  const count = state.clients ?? 0
  const connection = count > 0 ? `${t('shareClients')} · ${count}` : t('shareWaiting')
  return failure ? `${connection} · ${t(failure)}` : connection
})
watch(shareRunning, () => { reveal.value = false; revealRevision.value = 0; addressesExpanded.value = false })
watch(() => sharing.value.password, () => { reveal.value = false; revealRevision.value = 0 })
</script>

<template>
  <section class="page">
    <div class="connection-status share-status" aria-live="polite"
      @pointermove="mouseX.set($event.pointerType === 'mouse' ? $event.clientX : Infinity)" @pointerleave="mouseX.set(Infinity)">
      <span class="status-orbit" :class="shareRunning ? 'streaming' : 'stopped'"><span></span></span>
      <div class="connection-name">
        <span class="status-text" v-locale-text><Transition name="status-text"><strong :key="String(shareRunning)">{{ t(shareRunning ? (desktop ? 'shareActive' : 'shareRunning') : 'shareStopped') }}</strong></Transition></span>
        <small v-if="activityLabel" class="share-activity" v-locale-text>{{ activityLabel }}</small>
      </div>
      <div class="connection-control">
        <span v-locale-text class="connect-hint">{{ t(shareBusy ? 'pleaseWait' : shareRunning ? 'stopShare' : 'startShare') }}</span>
        <DockToggle variant="share" :active="shareRunning" :disabled="shareBusy || !shareAvailable || !shareReady"
          :mouse-x="mouseX" :label-override="t(shareRunning ? 'stopShare' : 'startShare')"
          :aria-label-override="t(shareRunning ? 'stopShare' : 'startShare')"
          :title="shareAvailable ? undefined : t('unsupported')" @toggle="toggleShare" />
      </div>
    </div>
    <div class="setting-group">
      <h2 v-locale-text>{{ t('connectionInfo') }}</h2>
      <dl class="settings-list about-list">
        <div class="setting-row share-ip-row">
          <dt v-locale-text>{{ t('localIp') }}</dt>
          <dd v-if="primary" class="share-ip-control">
            <span class="share-ip-value"><span class="share-primary-ip">{{ primary.ip }}</span><small v-if="primary.name">{{ primary.name }}</small></span>
            <CopyButton class="share-primary-copy" :value="primary.ip" :label="t('copyIp')" @failure="error = 'copyAddressFailed'" />
            <button v-if="others.length" class="address-toggle" :aria-expanded="addressesExpanded" aria-controls="share-other-addresses"
              :aria-label="t('otherAddresses')" :title="t('otherAddresses')" @click="addressesExpanded = !addressesExpanded">
              <span>{{ others.length }}</span><ChevronDown :size="15" :class="{ rotated: addressesExpanded }" />
            </button>
          </dd><dd v-else>—</dd>
        </div>
        <div v-if="others.length" id="share-other-addresses" class="delay-reveal share-other-addresses"
          :class="{ expanded: addressesExpanded }" :inert="!addressesExpanded">
          <div class="delay-content">
            <div v-for="item in others" :key="item.ip" class="setting-row nested share-other-row">
              <span class="share-other-name"><strong>{{ item.name || t('unknownNetwork') }}</strong><small v-if="item.description && item.description !== item.name">{{ item.description }}</small></span>
              <span class="share-other-value">{{ item.ip }}<CopyButton :value="item.ip" :label="t('copyIp')" :icon-size="14" @failure="error = 'copyAddressFailed'" /></span>
            </div>
          </div>
        </div>
        <div class="setting-row"><dt v-locale-text>{{ t('localId') }}</dt><dd class="share-id">{{ sharing.ident || '—' }}<small v-if="shareRunning && sharing.relayEnabled !== undefined" v-locale-text>{{ relayLabel }}</small></dd></div>
        <div class="setting-row"><dt v-locale-text>{{ t('password') }}</dt><dd v-if="sharing.password" class="share-secret">
          <!-- Replace the input immediately when masking. Only the incoming value animates; plaintext never fades out. -->
          <input :key="revealRevision" :class="{ 'secret-value-enter': revealRevision > 0 }"
            :type="reveal ? 'text' : 'password'" :value="sharing.password" readonly :aria-label="t('password')" autocomplete="off" />
          <button type="button" class="icon-button secret-toggle" :aria-label="t(reveal ? 'hidePassword' : 'showPassword')"
            :title="t(reveal ? 'hidePassword' : 'showPassword')" :aria-pressed="reveal" @click="toggleReveal">
            <span class="animated-action-icon" aria-hidden="true">
              <Transition name="action-icon">
                <EyeOff v-if="reveal" key="hide" :size="16" />
                <Eye v-else key="show" :size="16" />
              </Transition>
            </span>
          </button>
          <CopyButton :value="sharing.password" :label="t('copyPassword')" @failure="error = 'copyFailed'" />
          </dd><dd v-else-if="desktop"><input class="share-custom-password" v-model="shareCustomPassword" type="password" maxlength="128" autocomplete="off" :disabled="shareBusy" :placeholder="t('autoPassword')" :aria-label="t('password')" /></dd><dd v-else>—</dd></div>
        <div class="setting-row"><dt><label for="share-port" v-locale-text>{{ t('port') }}</label></dt><dd><input id="share-port" class="share-port" v-model.number="sharePort" type="number" min="1" max="65535" :disabled="shareRunning || shareBusy || !shareAvailable" /></dd></div>
      </dl>
    </div>
    <div v-if="desktop" class="setting-group">
      <h2 v-locale-text>{{ t('relay') }}</h2>
      <div class="settings-list">
        <div class="setting-row"><span class="setting-label">{{ t('enableRelay') }}</span><SettingSwitch :model-value="shareRelay" :disabled="shareRunning||shareBusy" :label="t('enableRelay')" @update:model-value="shareRelay=$event"/></div>
        <div class="delay-reveal" :class="{expanded:shareRelay}" :inert="!shareRelay">
          <div class="delay-content"><div class="setting-row share-relay-row"><label for="share-relay">{{ t('relayServer') }}</label><input id="share-relay" v-model="shareRelayHost" :placeholder="t('relayPlaceholder')" maxlength="200" :disabled="shareRunning||shareBusy||!shareRelay" /></div>
          <div class="setting-row share-relay-row"><label for="share-relay-secret">{{ t('relayPassword') }}</label><input id="share-relay-secret" v-model="shareRelayPassword" type="password" maxlength="128" autocomplete="off" :disabled="shareRunning||shareBusy||!shareRelay"/></div></div>
        </div>
      </div>
    </div>
  </section>
</template>
