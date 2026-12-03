import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { AdapterError } from './adapter'
import { createAppAdapter } from './desktopAdapter'
import { endpoint, type Device, type DeviceDraft, type Snapshot, type ShareStatus } from './types'
import type { MessageKey } from './i18n'

export function useDeviceBook() {
  const adapter = createAppAdapter()
  const desktop = adapter.kind === 'desktop'
  const snapshot = shallowRef<Snapshot>({ devices: [], activeId: null })
  const selectedId = ref('')
  const query = ref('')
  const onlineOnly = ref(false)
  const selected = computed(() => snapshot.value.devices.find(item => item.id === selectedId.value))
  const active = computed(() => snapshot.value.devices.find(item => item.id === snapshot.value.activeId))
  const isConnected = computed(() => !!selected.value && selected.value.id === active.value?.id)
  const busy = ref(false)
  const ready = ref(false)
  const mutatingLocked = computed(() => !ready.value || busy.value || !!snapshot.value.nativeBusy)
  const connectionLocked = computed(() => !adapter.sessionAvailable || busy.value || !selected.value ||
    (!isConnected.value && (!selected.value.online || !!active.value)))
  const phase = computed(() => isConnected.value ? 'streaming' : selected.value?.online === true ? 'waiting' : 'stopped')
  const statusTitle = computed<MessageKey>(() => !selected.value ? 'none' : isConnected.value ? 'connected' : selected.value.online === null ? 'unknownStatus' : selected.value.online ? 'available' : 'unavailable')
  const sharing = shallowRef<ShareStatus>({ running: false, port: 47777 })
  const shareRunning = computed(() => sharing.value.running)
  const sharePort = ref(47777)
  const shareBusy = ref(false)
  const shareReady = ref(false)
  let shareTimer: ReturnType<typeof setInterval> | undefined
  let shareRefreshing = false
  let shareRevision = 0
  const onlineCount = computed(() => snapshot.value.devices.filter(item => item.online === true).length)
  const filtered = computed(() => {
    const q = query.value.trim().toLowerCase()
    return snapshot.value.devices.filter(device => (!onlineOnly.value || device.online === true) &&
      (!q || [device.name, endpoint(device), device.platform].some(value => value.toLowerCase().includes(q))))
  })
  const notice = ref<MessageKey | null>(null)
  const error = ref<MessageKey | null>(null)
  let noticeTimer: ReturnType<typeof setTimeout> | undefined
  function errorKey(reason: unknown): MessageKey {
    if (reason instanceof AdapterError) return ({
      invalid: 'nameOrAddress', missing: 'deviceMissing', busy: 'activeElsewhere', offline: 'unavailable', active: 'activeDevice',
      storage: 'storageError', stale: 'staleBook', duplicate: 'duplicateName', native_busy: 'nativeBusy', unsupported: 'unsupported', share_start: 'shareError', port_busy: 'portBusy', share_stop: 'shareStopError',
    } as const)[reason.code]
    return 'storageError'
  }
  function showNotice(key: MessageKey) {
    notice.value = key
    clearTimeout(noticeTimer)
    noticeTimer = setTimeout(() => { notice.value = null }, 2600)
  }
  function selectDevice(id: string) { selectedId.value = id; error.value = null }
  function clearFilters() { query.value = ''; onlineOnly.value = false }
  function receive(value: Snapshot, preferred?: string) {
    ready.value = true
    snapshot.value = value
    if (preferred && value.devices.some(d => d.id === preferred)) selectedId.value = preferred
    if (!value.devices.some(d => d.id === selectedId.value)) selectedId.value = value.devices[0]?.id ?? ''
  }
  async function refresh() {
    if (busy.value) return
    busy.value = true
    error.value = null
    try { receive(await adapter.snapshot()) }
    catch (reason) { error.value = errorKey(reason) }
    finally { busy.value = false }
  }
  async function disconnect() {
    if (!active.value || busy.value || !adapter.sessionAvailable) return
    busy.value = true
    try { await adapter.disconnect(); receive(await adapter.snapshot()); showNotice('disconnectedNotice') }
    catch (reason) { error.value = errorKey(reason) } finally { busy.value = false }
  }
  async function toggleConnection() {
    if (!selected.value || connectionLocked.value) return
    if (isConnected.value) { await disconnect(); return }
    busy.value = true
    try {
      const device = selected.value
      await adapter.connect(device.id)
      receive(await adapter.snapshot())
      showNotice('connectedNotice')
    } catch (reason) { error.value = errorKey(reason) } finally { busy.value = false }
  }
  async function refreshShare() {
    if (!adapter.shareAvailable || shareBusy.value || shareRefreshing) return
    shareRefreshing = true
    const revision = shareRevision
    try {
      const state = await adapter.shareStatus()
      if (revision !== shareRevision) return
      sharing.value = state
      if (state.running) sharePort.value = state.port
      shareReady.value = true
    } catch (reason) {
      if (!shareReady.value) error.value = errorKey(reason)
    } finally { shareRefreshing = false }
  }
  async function toggleShare() {
    if (!adapter.shareAvailable || !shareReady.value || shareBusy.value) return
    if (!shareRunning.value && (!Number.isInteger(sharePort.value) || sharePort.value < 1 || sharePort.value > 65535)) {
      error.value = 'invalidPort'
      return
    }
    shareRevision++
    shareBusy.value = true
    error.value = null
    try {
      sharing.value = shareRunning.value ? await adapter.stopShare() : await adapter.startShare(sharePort.value)
      sharePort.value = sharing.value.port
    } catch (reason) { error.value = errorKey(reason) }
    finally { shareBusy.value = false }
  }
  async function saveDevice(editingId: string, draft: DeviceDraft): Promise<MessageKey | null> {
    if (mutatingLocked.value) return 'nativeBusy'
    busy.value = true
    try {
      const item = editingId ? await adapter.update(editingId, draft) : await adapter.add(draft)
      receive(await adapter.snapshot(), item.id)
      clearFilters()
      showNotice(editingId ? 'updated' : 'added')
      return null
    } catch (reason) { return errorKey(reason) }
    finally { busy.value = false }
  }
  async function removeSelected() {
    if (!selected.value || isConnected.value || mutatingLocked.value) return
    busy.value = true
    const device = selected.value
    try { await adapter.remove(device.id); receive(await adapter.snapshot()); showNotice('removed') }
    catch (reason) { error.value = errorKey(reason) } finally { busy.value = false }
  }
  function focusRefresh() { if (desktop) { void refresh(); void refreshShare() } }
  onMounted(() => {
    void refresh()
    void refreshShare()
    if (desktop) {
      window.addEventListener('focus', focusRefresh)
      shareTimer = setInterval(() => { if (shareRunning.value) void refreshShare() }, 1500)
    }
  })
  onUnmounted(() => {
    clearTimeout(noticeTimer)
    clearInterval(shareTimer)
    if (desktop) window.removeEventListener('focus', focusRefresh)
  })
  return { desktop, sessionAvailable: adapter.sessionAvailable, shareAvailable: adapter.shareAvailable, snapshot, selectedId, query, onlineOnly, selected, active, isConnected, busy, mutatingLocked,
    connectionLocked, phase, statusTitle, onlineCount, filtered, notice, error,
    selectDevice, clearFilters, refresh, disconnect, toggleConnection, sharing, shareRunning, sharePort, shareBusy, shareReady, toggleShare, refreshShare, saveDevice, removeSelected }
}
export type DeviceBook = ReturnType<typeof useDeviceBook>
export type { Device, DeviceDraft }
