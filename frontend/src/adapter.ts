// Note: 独立 mock 边界见 .agents/notes/implemented/architecture/2026-12-03-vue-mock-device-ui.md
import type { Device, DeviceAdapter, DeviceDraft, Snapshot, ShareStatus } from './types.ts'
const fixture: Device[] = [
  { id: 'demo-1', name: 'Desktop', platform: 'windows', mode: 'direct', host: '192.0.2.16', port: 47777, relay: '', ident: '', online: true },
  { id: 'demo-2', name: 'Laptop', platform: 'windows', mode: 'direct', host: '192.0.2.24', port: 47777, relay: '', ident: '', online: true },
  { id: 'demo-3', name: 'Linux workstation', platform: 'linux', mode: 'direct', host: '198.51.100.12', port: 47777, relay: '', ident: '', online: false },
  { id: 'demo-4', name: 'Home PC', platform: 'windows', mode: 'relay', host: '', port: 47777, relay: 'relay.example.invalid:47780', ident: 'DEMO-04', online: false },
]
export type AdapterErrorCode = 'invalid' | 'missing' | 'busy' | 'offline' | 'active' | 'storage' | 'stale' | 'duplicate' | 'native_busy' | 'unsupported' | 'share_start' | 'port_busy' | 'share_stop' | 'share_timeout' | 'share_cert' | 'python_start' | 'core_missing'
export class AdapterError extends Error {
  readonly code: AdapterErrorCode
  constructor(code: AdapterErrorCode) { super(code); this.code = code }
}
const normalize = (draft: DeviceDraft): DeviceDraft => {
  const value = { ...draft, name: draft.name.trim(), host: draft.host.trim(), relay: draft.relay.trim(), ident: draft.ident.trim().toUpperCase() }
  if (!value.name || (value.mode === 'direct' && (!value.host || !Number.isInteger(value.port) || value.port < 1 || value.port > 65535)) ||
    (value.mode === 'relay' && (!value.relay || !value.ident))) throw new AdapterError('invalid')
  return value
}
export function createMockAdapter(seed: readonly Device[] = fixture): DeviceAdapter {
  let devices = seed.map(item => ({ ...item }))
  let activeId: string | null = null
  let sequence = 0
  let sharing: ShareStatus = { running: false, port: 47777 }
  const find = (id: string) => {
    const device = devices.find(item => item.id === id)
    if (!device) throw new AdapterError('missing')
    return device
  }
  return {
    kind: 'mock',
    sessionAvailable: true,
    shareAvailable: true,
    snapshot(): Snapshot { return { devices: devices.map(item => ({ ...item })), activeId, sharing: { ...sharing } } },
    add(draft) {
      const value = normalize(draft)
      let id: string
      do { id = 'mock-' + ++sequence } while (devices.some(item => item.id === id))
      const device = { ...value, id }
      devices = [...devices, device]
      return { ...device }
    },
    update(id, draft) {
      find(id)
      if (activeId === id) throw new AdapterError('active')
      const device = { ...normalize(draft), id }
      devices = devices.map(item => item.id === id ? device : item)
      return { ...device }
    },
    remove(id) {
      find(id)
      if (activeId === id) throw new AdapterError('active')
      devices = devices.filter(item => item.id !== id)
    },
    connect(id) {
      const device = find(id)
      if (activeId && activeId !== id) throw new AdapterError('busy')
      if (!device.online) throw new AdapterError('offline')
      activeId = id
    },
    disconnect() { activeId = null },
    shareStatus() { return { ...sharing, ips: sharing.ips?.slice() } },
    startShare(port) {
      if (!Number.isInteger(port) || port < 1 || port > 65535) throw new AdapterError('invalid')
      sharing = { running: true, port, ips: ['192.0.2.10'], ident: 'DEMO-01', password: 'DEMO-PASSWORD' }
      return { ...sharing, ips: sharing.ips?.slice() }
    },
    stopShare() { sharing = { running: false, port: sharing.port }; return { ...sharing } },
  }
}
