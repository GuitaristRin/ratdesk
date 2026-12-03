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
}
export interface Snapshot {
  devices: Device[]
  activeId: string | null
  nativeBusy?: boolean
  version?: string
  sharing?: ShareStatus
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
  connect(id: string): AdapterResult<void>
  disconnect(): AdapterResult<void>
  shareStatus(): AdapterResult<ShareStatus>
  startShare(port: number): AdapterResult<ShareStatus>
  stopShare(): AdapterResult<ShareStatus>
}
export function endpoint(device: Device) {
  return device.mode === 'direct' ? `${device.host}:${device.port}` : `${device.ident} · ${device.relay}`
}
