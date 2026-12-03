export type Platform = 'windows' | 'linux' | 'other'
export type Mode = 'direct' | 'relay'
export interface Device {
  id: string
  name: string
  platform: Platform
  mode: Mode
  host: string
  port: number
  relay: string
  ident: string
  /** null = real book metadata has not been probed; never infer offline */
  online: boolean | null
}
export type DeviceDraft = Omit<Device, 'id'>
export interface ShareAddress {
  ip: string
  name: string
  description?: string
}
export interface ShareStatus {
  running: boolean
  port: number
  ips?: string[]
  addresses?: ShareAddress[]
  ident?: string
  password?: string
  clients?: number
  lastEvent?: 'waiting' | 'connected' | 'disconnected' | 'auth_failed' | 'version_mismatch' | 'auth_locked'
  relayEnabled?: boolean
  relayState?: "connecting" | "ready" | "offline"
  unexpectedExit?: boolean
}
export interface SessionState {
  activeId: string | null
  caps: Record<string, boolean | string>
  cwd?: string | null
  version?: string | null
  passwordSaved?: boolean | null
}
export interface ShareOptions { relay?: string; relayPassword?: string; password?: string }
export interface Credentials { password: string; relayPassword?: string; fingerprint?: string; remember?: boolean }
export type RemoteOp = 'connect' | 'disconnect' | 'status' | 'probe' | 'wake' | 'files' | 'mkdir' | 'delete' | 'upload' | 'upload_folder' | 'upload_drop' | 'download' | 'terminal' | 'info' | 'speed' | 'clip_get' | 'clip_set' | 'screen' | 'save_screen' | 'desktop_start' | 'desktop_stop' | 'desktop_frame' | 'desktop_control' | 'desktop_input' | 'progress' | 'cancel'
export interface RemoteRequest { op: RemoteOp; [key: string]: unknown }
export interface RemoteReply { ok: boolean; error?: string; detail?: string; fingerprint?: string; state?: SessionState; [key: string]: unknown }
export interface Snapshot {
  devices: Device[]
  activeId: string | null
  nativeBusy?: boolean
  version?: string
  sharing?: ShareStatus
  session?: SessionState
}
export type AdapterResult<T> = T | Promise<T>
export interface DeviceAdapter {
  readonly kind: 'mock' | 'desktop'
  readonly sessionAvailable: boolean
  readonly shareAvailable: boolean
  snapshot(): AdapterResult<Snapshot>
  add(draft: DeviceDraft): AdapterResult<Device>
  update(id: string, draft: DeviceDraft): AdapterResult<Device>
  remove(id: string): AdapterResult<void>
  connect(id: string, credentials?: Credentials): AdapterResult<void>
  disconnect(): AdapterResult<void>
  remote?(request: RemoteRequest): AdapterResult<RemoteReply>
  shareStatus(): AdapterResult<ShareStatus>
  startShare(port: number, options?: ShareOptions): AdapterResult<ShareStatus>
  stopShare(): AdapterResult<ShareStatus>
}
export function endpoint(device: Device) {
  return device.mode === 'direct' ? `${device.host}:${device.port}` : `${device.ident} · ${device.relay}`
}
