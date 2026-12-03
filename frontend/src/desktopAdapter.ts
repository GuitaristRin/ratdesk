// Note: .agents/notes/implemented/architecture/2026-12-03-native-hostbook-boundary.md
import { AdapterError, type AdapterErrorCode, createMockAdapter } from './adapter.ts'
import type { Device, DeviceAdapter, DeviceDraft, ShareStatus } from './types.ts'

export interface HostbookSnapshot {
  devices: Device[]
  revision: string
  nativeBusy: boolean
  changedId: string | null
  version: string
}
type MetadataDraft = Omit<DeviceDraft, 'online'>
type HostRequest = { op: 'list' } | { op: 'add'; revision: string; draft: MetadataDraft } |
  { op: 'update'; revision: string; id: string; draft: MetadataDraft } | { op: 'remove'; revision: string; id: string }
type HostResult = { ok: true; snapshot: HostbookSnapshot } | { ok: false; error: AdapterErrorCode }
export type ShareRequest = { op: 'status' | 'stop' } | { op: 'start'; port: number }
export type ShareResult = { ok: true; state: ShareStatus } | { ok: false; error: AdapterErrorCode }
export interface HostBridge {
  request(request: HostRequest): Promise<HostResult>
  share?(request: ShareRequest): Promise<ShareResult>
  openRepository?(): Promise<boolean>
}
const metadata = (draft: DeviceDraft): MetadataDraft => ({
  name: draft.name, mode: draft.mode, platform: draft.platform, host: draft.host,
  port: draft.port, relay: draft.relay, ident: draft.ident,
})
export function createDesktopAdapter(bridge: HostBridge): DeviceAdapter {
  let current: HostbookSnapshot | null = null
  const request = async (value: HostRequest) => {
    let result: HostResult
    try { result = await bridge.request(value) }
    catch { throw new AdapterError('storage') }
    if (!result.ok) throw new AdapterError(result.error)
    current = result.snapshot
    return current
  }
  const share = async (value: ShareRequest) => {
    if (!bridge.share) throw new AdapterError('unsupported')
    let result: ShareResult
    try { result = await bridge.share(value) } catch { throw new AdapterError('share_start') }
    if (!result.ok) throw new AdapterError(result.error)
    return result.state
  }
  const revision = () => {
    if (!current) throw new AdapterError('storage')
    if (current.nativeBusy) throw new AdapterError('native_busy')
    return current.revision
  }
  const updated = (value: HostbookSnapshot) => {
    const item = value.devices.find(device => device.id === value.changedId)
    if (!item) throw new AdapterError('missing')
    return { ...item }
  }
  return {
    kind: 'desktop',
    sessionAvailable: false,
    shareAvailable: !!bridge.share,
    async snapshot() {
      const value = await request({ op: 'list' })
      return { devices: value.devices.map(item => ({ ...item })), activeId: null, nativeBusy: value.nativeBusy, version: value.version }
    },
    async add(draft) { return updated(await request({ op: 'add', revision: revision(), draft: metadata(draft) })) },
    async update(id, draft) { return updated(await request({ op: 'update', id, revision: revision(), draft: metadata(draft) })) },
    async remove(id) { await request({ op: 'remove', id, revision: revision() }) },
    async connect() { throw new AdapterError('unsupported') },
    async disconnect() { throw new AdapterError('unsupported') },
    shareStatus() { return share({ op: 'status' }) },
    startShare(port) { return share({ op: 'start', port }) },
    stopShare() { return share({ op: 'stop' }) },
  }
}
declare global { interface Window { __RATDESK_LOCAL_BRIDGE__?: HostBridge } }
export function createAppAdapter(): DeviceAdapter {
  if (typeof window !== 'undefined' && window.__RATDESK_LOCAL_BRIDGE__) return createDesktopAdapter(window.__RATDESK_LOCAL_BRIDGE__)
  return createMockAdapter()
}
