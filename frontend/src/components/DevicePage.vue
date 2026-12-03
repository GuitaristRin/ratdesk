<script setup lang="ts">
import { computed, ref } from 'vue'
import { ChevronRight, Clipboard, ClipboardPaste, Folder, Info, Laptop, Monitor, Network, Search, Terminal, Camera, Zap, X, Edit2, Trash2, RefreshCw } from 'lucide-vue-next'
import { useMotionValue } from 'motion-v'
import DockToggle from './DockToggle.vue'
import SettingSwitch from './SettingSwitch.vue'
import DeviceEditor from './DeviceEditor.vue'
import { t, vLocaleText } from '../i18n'
import { endpoint, type Device } from '../types'
import type { DeviceBook } from '../useDeviceBook'

const props = defineProps<{ book: DeviceBook }>()
const { desktop, snapshot, selectedId, query, onlineOnly, selected, active, isConnected, busy, mutatingLocked,
  connectionLocked, phase, statusTitle, onlineCount, filtered, selectDevice, clearFilters,
  refresh, disconnect, toggleConnection, saveDevice, removeSelected } = props.book
const selectedIndex = computed(() => filtered.value.findIndex(device => device.id === selectedId.value))
const mouseX = useMotionValue(Infinity)
const editor = ref<InstanceType<typeof DeviceEditor> | null>(null)
const actions = [
  { label: 'desktop', icon: Monitor }, { label: 'files', icon: Folder }, { label: 'terminal', icon: Terminal },
  { label: 'speed', icon: Zap }, { label: 'clipget', icon: Clipboard }, { label: 'clipset', icon: ClipboardPaste },
  { label: 'screen', icon: Camera }, { label: 'info', icon: Info }, { label: 'wake', icon: Network },
] as const
function openEditor(device?: Device) { if (!mutatingLocked.value) void editor.value?.open(device) }
function confirmDelete() { if (window.confirm(t('confirmRemoveDevice'))) void removeSelected() }
defineExpose({ openEditor })
</script>

<template>
  <section class="page">
    <div class="connection-status" aria-live="polite"
      @pointermove="mouseX.set($event.pointerType === 'mouse' ? $event.clientX : Infinity)" @pointerleave="mouseX.set(Infinity)">
      <span class="status-orbit" :class="phase"><span></span></span>
      <div class="connection-name">
        <span v-if="selected" class="eyebrow" :title="endpoint(selected)">{{ selected.name }}<span class="endpoint"> · {{ endpoint(selected) }}</span></span>
        <span class="status-text" v-locale-text><Transition name="status-text"><strong :key="statusTitle">{{ t(statusTitle) }}</strong></Transition></span>
      </div>
      <div class="connection-control">
        <span v-locale-text class="connect-hint">{{ t(isConnected ? 'disconnect' : 'connect') }}</span>
        <DockToggle :active="isConnected" :disabled="connectionLocked" :mouse-x="mouseX"
          :aria-label-override="desktop ? t('connect') : undefined"
          :title="desktop ? t('unsupported') : undefined" @toggle="toggleConnection" />
      </div>
    </div>
    <div v-if="desktop && snapshot.nativeBusy" class="active-notice">
      <span>{{ t('nativeBusy') }}</span><button class="button secondary" :disabled="busy" @click="refresh"><RefreshCw :size="13" />{{ t('refresh') }}</button>
    </div>
    <div v-else-if="active && !isConnected" class="active-notice">
      <span>{{ t('connectedAs') }} · {{ active.name }}</span><button class="button secondary" @click="disconnect">{{ t('disconnectFirst') }}</button>
    </div>
    <section class="setting-group device-group">
      <div class="group-heading"><h2 v-locale-text>{{ t('devices') }}</h2><span class="count-label" v-locale-text>{{ snapshot.devices.length }} {{ t('deviceCount') }}<template v-if="!desktop"> · {{ onlineCount }} {{ t('onlineCount') }}</template></span></div>
      <div class="device-toolbar">
        <div class="search-field"><Search :size="15" :stroke-width="1.65" />
          <input v-model="query" type="search" :aria-label="t('search')" :placeholder="t('search')" />
          <button v-if="query" class="icon-button clear-search" :aria-label="t('clear')" @click="query = ''"><X :size="13" /></button>
        </div>
        <label class="filter-control" :title="desktop ? t('unknownFilter') : undefined"><span v-locale-text>{{ t('onlineOnly') }}</span>
          <SettingSwitch :model-value="onlineOnly" :label="t('onlineOnly')" @update:model-value="onlineOnly = $event" />
        </label>
      </div>
      <div class="settings-list device-list" role="group" :aria-label="t('devices')">
        <span class="device-highlight" :class="{ visible: selectedIndex >= 0 }"
          :style="{ transform: 'translateY(calc(' + Math.max(selectedIndex, 0) + ' * var(--device-row-height)))' }" aria-hidden="true"></span>
        <TransitionGroup tag="div" name="device-list" class="device-rows">
        <button v-for="device in filtered" :key="device.id" class="setting-row device-row"
          :class="{ 'device-selected': selectedId === device.id }" :aria-pressed="selectedId === device.id"
          @click="selectDevice(device.id)" :title="endpoint(device)">
          <span class="device-icon"><component :is="device.name.toLowerCase().includes('laptop') ? Laptop : Monitor" :size="19" :stroke-width="1.6" /></span>
          <span class="device-text"><strong>{{ device.name }}</strong><small>{{ endpoint(device) }}<span class="platform"> · {{ device.platform === 'windows' ? 'Windows' : device.platform === 'linux' ? 'Linux' : t('other') }}</span></small></span>
          <span class="device-state" :class="{ live: device.online === true }"><i aria-hidden="true"></i><span v-locale-text>{{ device.id === active?.id ? t('connected') : t(device.online === null ? 'unknown' : device.online ? 'online' : 'offline') }}</span></span>
          <ChevronRight class="row-chevron" :size="15" :stroke-width="1.6" />
        </button>
        <div v-if="!filtered.length" key="empty-state" class="empty-state"><span>{{ t(busy ? 'loadingBook' : desktop && onlineOnly && snapshot.devices.length ? 'unknownFilter' : snapshot.devices.length ? 'empty' : 'emptyAll') }}</span><button v-if="snapshot.devices.length" class="button secondary" @click="clearFilters">{{ t('clear') }}</button><button v-else-if="desktop" class="button secondary" :disabled="busy" @click="refresh">{{ t('refresh') }}</button></div>
        </TransitionGroup>
      </div>
      <div v-if="selected" class="device-footer">
        <span class="page-note" v-locale-text>{{ t(selected.mode === 'direct' ? 'direct' : 'relay') }}</span>
        <div class="inline-actions"><button v-if="desktop" class="icon-text" :disabled="busy" :aria-label="t('refresh')" :title="t('refresh')" @click="refresh"><RefreshCw :size="13" /></button><button class="icon-text" :disabled="isConnected || mutatingLocked" @click="openEditor(selected)"><Edit2 :size="13" />{{ t('edit') }}</button><button class="icon-text" :disabled="isConnected || mutatingLocked" @click="confirmDelete"><Trash2 :size="13" />{{ t('remove') }}</button></div>
      </div>
    </section>
    <section class="setting-group">
      <div class="group-heading"><h2 v-locale-text>{{ t('actions') }}</h2></div>
      <div class="settings-list action-grid">
        <button v-for="item in actions" :key="item.label" class="mock-action" disabled><component :is="item.icon" :size="17" :stroke-width="1.6" /><span v-locale-text>{{ t(item.label) }}</span></button>
      </div>
    </section>
    <DeviceEditor ref="editor" :desktop="desktop" :busy="mutatingLocked" :save="saveDevice" />
  </section>
</template>
