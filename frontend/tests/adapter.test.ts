import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createMockAdapter, AdapterError } from '../src/adapter.ts'
import type { DeviceDraft } from '../src/types.ts'
const draft: DeviceDraft = { name: '  New host ', platform: 'other', mode: 'direct', host: '192.0.2.111', port: 47777, relay: '', ident: '', online: true }
test('mock add, update and delete only change independent snapshot data', () => {
  const adapter = createMockAdapter()
  const initial = adapter.snapshot()
  const added = adapter.add(draft)
  assert.equal(added.name, 'New host')
  assert.equal(adapter.snapshot().devices.length, initial.devices.length + 1)
  added.name = 'mutated'
  assert.equal(adapter.snapshot().devices.at(-1)?.name, 'New host')
  adapter.update(added.id, { ...draft, name: 'Edited host' })
  assert.equal(adapter.snapshot().devices.at(-1)?.name, 'Edited host')
  adapter.remove(added.id)
  assert.deepEqual(adapter.snapshot(), initial)
})
test('one mock session, offline and active host restrictions', () => {
  const adapter = createMockAdapter()
  assert.throws(() => adapter.connect('demo-3'), { code: 'offline' })
  adapter.connect('demo-1')
  assert.equal(adapter.snapshot().activeId, 'demo-1')
  assert.throws(() => adapter.connect('demo-2'), { code: 'busy' })
  assert.throws(() => adapter.remove('demo-1'), { code: 'active' })
  assert.throws(() => adapter.update('demo-1', draft), { code: 'active' })
  adapter.disconnect()
  assert.equal(adapter.snapshot().activeId, null)
  adapter.connect('demo-2')
  assert.equal(adapter.snapshot().activeId, 'demo-2')
})
test('validate incomplete direct and relay records without accessing network', () => {
  const adapter = createMockAdapter([])
  assert.throws(() => adapter.add({ ...draft, port: 65536 }), AdapterError)
  assert.throws(() => adapter.add({ ...draft, name: ' ' }), { code: 'invalid' })
  assert.throws(() => adapter.add({ ...draft, mode: 'relay' }), { code: 'invalid' })
  const record = adapter.add({ ...draft, mode: 'relay', host: '', relay: 'relay.example.invalid:47780', ident: 'demo-7' })
  assert.equal(record.ident, 'DEMO-7')
  assert.equal(adapter.snapshot().devices.length, 1)
})

test('mock sharing stays within an independent in-memory snapshot', () => {
  const adapter = createMockAdapter()
  assert.equal(adapter.sessionAvailable, true)
  assert.deepEqual(adapter.snapshot().sharing, { running: false, port: 47777 })
  assert.throws(() => adapter.startShare(0), { code: 'invalid' })
  adapter.startShare(47778)
  assert.equal(adapter.snapshot().sharing.running, true)
  assert.equal(adapter.snapshot().sharing.port, 47778)
  assert.deepEqual(adapter.snapshot().sharing.ips, ['192.0.2.10'])
  assert.equal(createMockAdapter().snapshot().sharing.running, false)
  adapter.stopShare()
  assert.deepEqual(adapter.snapshot().sharing, { running: false, port: 47778 })
})
