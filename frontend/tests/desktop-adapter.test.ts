import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createAppAdapter, createDesktopAdapter, SessionFailure, type HostBridge, type HostbookSnapshot } from '../src/desktopAdapter.ts'
import type { Device, DeviceDraft } from '../src/types.ts'
const original: Device = { id: 'Local PC', name: 'Local PC', mode: 'direct', platform: 'windows',
  host: '192.0.2.5', port: 47777, relay: '', ident: '', online: null }
test('desktop adapter sends metadata and revision without launching or faking a session', async () => {
  const requests: unknown[] = []
  let response: HostbookSnapshot = { devices: [original], nativeBusy: false, revision: 'rev-1', changedId: null, version: '1.18' }
  const bridge: HostBridge = {
    async request(request) {
      requests.push(request)
      if (request.op === 'add') response = { ...response, devices: [...response.devices, { id: request.draft.name, ...request.draft, online: null }], changedId: request.draft.name, revision: 'rev-2' }
      return { ok: true, snapshot: response }
    },
  }
  const adapter = createDesktopAdapter(bridge)
  const initial = await adapter.snapshot()
  assert.equal(initial.devices[0].online, null)
  assert.equal(initial.activeId, null)
  const draft: DeviceDraft = { ...original, name: 'A new record', online: true }
  const added = await adapter.add(draft)
  assert.equal(added.name, draft.name)
  const sent = requests[1] as { revision: string; draft: Record<string, unknown> }
  assert.equal(sent.revision, 'rev-1')
  assert.equal('online' in sent.draft, false)
  assert.equal('password' in sent.draft, false)
  assert.equal(adapter.sessionAvailable, false)
  assert.equal('openNative' in adapter, false)
  assert.equal((await adapter.snapshot()).activeId, null)
  await assert.rejects(() => Promise.resolve(adapter.connect(original.id)), { code: 'unsupported' })
  await assert.rejects(() => Promise.resolve(adapter.startShare(47777)), { code: 'unsupported' })
})
test('native lock and storage failure are explicit', async () => {
  let calls = 0
  const adapter = createDesktopAdapter({
    async request() {
      calls++
      return { ok: true, snapshot: { devices: [original], nativeBusy: true, revision: '1', changedId: null, version: '1.18' } }
    },
  })
  await adapter.snapshot()
  await assert.rejects(() => Promise.resolve(adapter.remove(original.id)), { code: 'native_busy' })
  assert.equal(calls, 1)
})

test('desktop shares through narrowly scoped start/status/stop IPC with independent capability', async () => {
  const calls: unknown[] = []
  let running = false
  const adapter = createDesktopAdapter({
    async request() {
      return { ok: true, snapshot: { devices: [original], nativeBusy: false, revision: '1', changedId: null, version: '1.18' } }
    },
    async share(req) {
      calls.push(req)
      if (req.op === 'start') running = true
      if (req.op === 'stop') running = false
      return { ok: true, state: { running, port: 47777, ...(running ? { ips: ['192.0.2.10'], ident: 'FIXTURE', password: 'TEST_FIXTURE_ONLY' } : {}) } }
    },
  })
  assert.equal(adapter.sessionAvailable, false)
  assert.equal(adapter.shareAvailable, true)
  assert.equal((await adapter.shareStatus()).running, false)
  assert.equal((await adapter.startShare(47777)).running, true)
  assert.equal((await adapter.startShare(47777)).password, 'TEST_FIXTURE_ONLY')
  assert.equal((await adapter.stopShare()).password, undefined)
  assert.deepEqual(calls, [{ op: 'status' }, { op: 'start', port: 47777 }, { op: 'start', port: 47777 }, { op: 'stop' }])
})

test('desktop adapter handles session lifecycle, probe online map, and disconnect failures', async () => {
  let failSession = false
  let failDisconnect = false
  let sessionState = { activeId: null as string | null, caps: {} as Record<string, boolean> }
  const adapter = createDesktopAdapter({
    async request(req) {
      if (req.op === 'update') {
        const updated: Device = { ...original, ...req.draft, id: req.id, online: null }
        return { ok: true, snapshot: { devices: [updated], nativeBusy: false, revision: 'rev-2', changedId: req.id, version: '1.18' } }
      }
      return { ok: true, snapshot: { devices: [original], nativeBusy: false, revision: 'rev-1', changedId: null, version: '1.18' } }
    },
    async session(req) {
      if (failSession) throw new Error('ipc crashed')
      if (req.op === 'status') return { ok: true, state: sessionState }
      if (req.op === 'probe') return { ok: true, online: { [original.id]: false } }
      if (req.op === 'connect') {
        if (req.password === 'bad') return { ok: false, error: 'auth_failed' }
        sessionState = { activeId: req.id, caps: { exec: true } }
        return { ok: true, state: sessionState }
      }
      if (req.op === 'disconnect') {
        if (failDisconnect) return { ok: false, error: 'not_connected' }
        sessionState = { activeId: null, caps: {} }
        return { ok: true, state: sessionState }
      }
      return { ok: false, error: 'connection_lost' }
    },
  })

  assert.equal(adapter.sessionAvailable, true)
  const probed = await adapter.remote({ op: 'probe', ids: [original.id] })
  assert.equal(probed.ok, true)
  assert.equal((await adapter.snapshot()).devices[0].online, false)

  await assert.rejects(() => Promise.resolve(adapter.connect(original.id, { password: 'bad' })), (err: unknown) => {
    assert.ok(err instanceof SessionFailure)
    assert.equal(err.reply.error, 'auth_failed')
    return true
  })

  await adapter.connect(original.id, { password: 'ok', remember: true })
  const connected = await adapter.snapshot()
  assert.equal(connected.activeId, original.id)
  assert.equal(connected.devices[0].online, true)

  const edited = await adapter.update(original.id, { ...original, name: 'Renamed PC', online: false })
  assert.equal(edited.name, 'Renamed PC')

  failDisconnect = true
  await assert.rejects(() => Promise.resolve(adapter.disconnect()), SessionFailure)
  failDisconnect = false
  await adapter.connect(original.id, { password: 'ok' })
  await adapter.disconnect()
  assert.equal((await adapter.snapshot()).activeId, null)

  failSession = true
  const crashed = await adapter.remote({ op: 'status' })
  assert.equal(crashed.ok, false)
  assert.equal(crashed.error, 'connection_lost')
  failSession = false
  assert.equal(new SessionFailure({ ok: false }).message, 'remote_error')
})

test('desktop adapter wraps bridge transport errors and createAppAdapter falls back to mock', async () => {
  const noSession = createDesktopAdapter({
    async request() { throw new Error('disk offline') },
    async share() { throw new Error('port failed') },
  })
  assert.equal((await noSession.remote({ op: 'status' })).error, 'unsupported')
  await assert.rejects(() => Promise.resolve(noSession.disconnect()), { code: 'unsupported' })
  await assert.rejects(() => Promise.resolve(noSession.snapshot()), { code: 'storage' })
  await assert.rejects(() => Promise.resolve(noSession.add({ ...original, online: null })), { code: 'storage' })
  await assert.rejects(() => Promise.resolve(noSession.shareStatus()), { code: 'share_start' })

  const errorAdapter = createDesktopAdapter({
    async request(req) {
      if (req.op === 'add') return { ok: true, snapshot: { devices: [], nativeBusy: false, revision: '2', changedId: 'missing-id', version: '1.18' } }
      if (req.op === 'remove') return { ok: false, error: 'conflict' }
      return { ok: true, snapshot: { devices: [original], nativeBusy: false, revision: '1', changedId: null, version: '1.18' } }
    },
    async share() { return { ok: false, error: 'share_busy' } },
  })
  await errorAdapter.snapshot()
  await assert.rejects(() => Promise.resolve(errorAdapter.add({ ...original, online: null })), { code: 'missing' })
  await assert.rejects(() => Promise.resolve(errorAdapter.remove(original.id)), { code: 'conflict' })
  await assert.rejects(() => Promise.resolve(errorAdapter.stopShare()), { code: 'share_busy' })

  const fallback = createAppAdapter()
  assert.equal(fallback.kind, 'mock')
})
