// Test-only isolated host bridge. No user-facing browser launcher.
import { spawn } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { isAbsolute } from 'node:path'
const script = fileURLToPath(new URL('../../pc/ratdesk.py', import.meta.url))
const maxResponse = 2 * 1024 * 1024
const deadline = 12000

export function createLocalHostBridge({ home } = {}) {
  if (!home) throw Error('Fixture home required')
  const python = process.env.RATDESK_PYTHON || (process.platform === 'win32' ? 'python.exe' : 'python3')
  if (process.env.RATDESK_PYTHON && !isAbsolute(python)) throw Error('RATDESK_PYTHON must be an absolute executable path')
  const env = home ? { ...process.env, USERPROFILE: home, HOME: home } : process.env
  function request(req) {
    if (!req || !['list', 'add', 'update', 'remove'].includes(req.op)) return Promise.resolve({ ok: false, error: 'invalid' })
    const payload = JSON.stringify(req)
    if (Buffer.byteLength(payload) > 65536) return Promise.resolve({ ok: false, error: 'invalid' })
    return new Promise(resolve => {
      const child = spawn(python, ['-B', script, 'ui-hosts'], { env, windowsHide: true, stdio: ['pipe', 'pipe', 'ignore'], shell: false })
      let complete = false
      let size = 0
      const parts = []
      const timer = setTimeout(() => { child.kill(); finish({ ok: false, error: 'storage' }) }, deadline)
      function finish(result) {
        if (complete) return
        complete = true
        clearTimeout(timer)
        resolve(result)
      }
      child.on('error', () => finish({ ok: false, error: 'storage' }))
      child.stdin.on('error', () => { child.kill(); finish({ ok: false, error: 'storage' }) })
      child.stdout.on('data', chunk => {
        size += chunk.length
        if (size > maxResponse) { child.kill(); finish({ ok: false, error: 'storage' }) }
        else parts.push(chunk)
      })
      child.on('close', code => {
        if (code !== 0 || size > maxResponse) return finish({ ok: false, error: 'storage' })
        try {
          const value = JSON.parse(Buffer.concat(parts).toString('utf8'))
          if (typeof value.ok !== 'boolean') throw Error('invalid response')
          finish(value)
        } catch { finish({ ok: false, error: 'storage' }) }
      })
      child.stdin.end(payload, 'utf8')
    })
  }
  let state = { running: false, port: 47777 }
  const share = async req => {
    if (req.op === 'start') state = { running: true, port: req.port, ips: ['198.51.100.20', '192.0.2.10', '203.0.113.40'], addresses: [{ ip: '192.0.2.10', name: 'Ethernet', description: 'Physical adapter' }, { ip: '198.51.100.20', name: 'Virtual adapter A', description: 'Test tunnel' }, { ip: '203.0.113.40', name: 'Virtual adapter B' }], ident: 'DEMO-01', password: 'TEST_FIXTURE_ONLY', clients: 0, lastEvent: 'waiting', relayEnabled: false }
    else if (req.op === 'stop') state = { running: false, port: state.port }
    else if (req.op !== 'status') return { ok: false, error: 'invalid' }
    return { ok: true, state }
  }
  let opened = 0
  return { request, share, setShareActivity(clients, lastEvent) { state = { ...state, clients, lastEvent } }, openRepository: async () => (++opened > 0), repositoryOpenCount: () => opened }
}

export async function attachLocalHost(page, expectedUrl, bridge) {
  // Only this one local page in its top frame can invoke the local hostbook operation.
  await page.exposeBinding('__ratdeskLocalInvoke', ({ frame }, method, payload) => {
    if (frame !== page.mainFrame() || frame.url() !== expectedUrl) throw Error('Invalid local origin')
    if (method === 'hostbook') return bridge.request(payload)
    if (method === 'share') return bridge.share(payload)
    if (method === 'session' && bridge.session) return bridge.session(payload)
    if (method === 'open_repository' && payload === null) return bridge.openRepository()
    throw Error('Unknown local command')
  })
  await page.addInitScript(hasSession => {
    Object.defineProperty(window, '__RATDESK_LOCAL_BRIDGE__', {
      value: Object.freeze({
        request: request => window.__ratdeskLocalInvoke('hostbook', request),
        share: request => window.__ratdeskLocalInvoke('share', request),
        ...(hasSession ? { session: request => window.__ratdeskLocalInvoke('session', request.op==='upload_drop' ? {op:'upload_drop',names:request.files.map(f=>f.name)} : request) } : {}),
        openRepository: () => window.__ratdeskLocalInvoke('open_repository', null),
      }), writable: false, configurable: false,
    })
  }, !!bridge.session)
}
