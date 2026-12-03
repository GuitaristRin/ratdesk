import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createDesktopAdapter, type HostBridge, type HostbookSnapshot } from '../src/desktopAdapter.ts'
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
