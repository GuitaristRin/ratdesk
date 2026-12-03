// Note: .agents/notes/implemented/architecture/2026-12-03-native-hostbook-boundary.md
import { AdapterError, type AdapterErrorCode, createMockAdapter } from './adapter.ts'
import type { Credentials, Device, DeviceAdapter, DeviceDraft, ShareStatus, ShareOptions, RemoteReply, RemoteRequest, SessionState } from './types.ts'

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
export type ShareRequest = { op: 'status' | 'stop' } | ({ op: 'start'; port: number } & ShareOptions)
export type ShareResult = { ok: true; state: ShareStatus } | { ok: false; error: AdapterErrorCode }
export interface HostBridge {
  request(request: HostRequest): Promise<HostResult>
  share?(request: ShareRequest): Promise<ShareResult>
  session?(request: RemoteRequest): Promise<RemoteReply>
  openRepository?(): Promise<boolean>
}
const metadata = (draft: DeviceDraft): MetadataDraft => ({
  name: draft.name, mode: draft.mode, platform: draft.platform, host: draft.host,
  port: draft.port, relay: draft.relay, ident: draft.ident,
})
export class SessionFailure extends Error {
  readonly reply: RemoteReply
  constructor(reply: RemoteReply) { super(reply.error || 'remote_error'); this.reply = reply }
}
export function createDesktopAdapter(bridge: HostBridge): DeviceAdapter {
  let current: HostbookSnapshot | null = null
  let session: SessionState = { activeId: null, caps: {} }
  let online: Record<string, boolean | null> = {}
  const remote = async (value: RemoteRequest): Promise<RemoteReply> => {
    if (!bridge.session) return { ok: false, error: 'unsupported' }
    let reply: RemoteReply
    try { reply = await bridge.session(value) }
    catch { reply = { ok: false, error: 'connection_lost' } }
    if (reply.ok && reply.state) session = reply.state
    if (reply.ok && value.op === 'probe') online = reply.online as Record<string, boolean | null>
    if (!reply.ok && ['connection_lost', 'session_timeout', 'cancelled_session', 'not_connected'].includes(reply.error || '')) session = { activeId: null, caps: {} }
    return reply
  }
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
    sessionAvailable: !!bridge.session,
    shareAvailable: !!bridge.share,
    async snapshot() {
      const value = await request({ op: 'list' })
      if (bridge.session) await remote({ op: 'status' })
      return { devices: value.devices.map(item => ({ ...item, online: item.id === session.activeId ? true : online[item.id] ?? null })),
        activeId: session.activeId, session, nativeBusy: value.nativeBusy, version: value.version }
    },
    async add(draft) { return updated(await request({ op: 'add', revision: revision(), draft: metadata(draft) })) },
    async update(id, draft) { return updated(await request({ op: 'update', id, revision: revision(), draft: metadata(draft) })) },
    async remove(id) { await request({ op: 'remove', id, revision: revision() }) },
    async connect(id: string, credentials?: Credentials) {
      if (!bridge.session) throw new AdapterError('unsupported')
      const reply = await remote({ op: 'connect', id, password: credentials?.password ?? '', relayPassword: credentials?.relayPassword ?? '', fingerprint: credentials?.fingerprint ?? '', remember: !!credentials?.remember })
      if (!reply.ok) throw new SessionFailure(reply)
    },
    async disconnect() {
      if (!bridge.session) throw new AdapterError('unsupported')
      const reply = await remote({ op: 'disconnect' })
      if (!reply.ok) throw new SessionFailure(reply)
    },
    remote,
    shareStatus() { return share({ op: 'status' }) },
    startShare(port, options) { return share({ op: 'start', port, ...options }) },
    stopShare() { return share({ op: 'stop' }) },
  }
}
declare global { interface Window { __RATDESK_LOCAL_BRIDGE__?: HostBridge } }
export function createAppAdapter(): DeviceAdapter {
  if (typeof window !== 'undefined' && window.__RATDESK_LOCAL_BRIDGE__) return createDesktopAdapter(window.__RATDESK_LOCAL_BRIDGE__)
  return createMockAdapter()
}
