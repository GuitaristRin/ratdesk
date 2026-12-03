import assert from 'node:assert/strict'
import { mkdtemp, mkdir, readFile, writeFile, rm } from 'node:fs/promises'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { chromium } from 'playwright-core'
import { attachLocalHost, createLocalHostBridge } from '../scripts/local-host.mjs'

const output = resolve('../.artifacts/ratdesk-ui')
await mkdir(output, { recursive: true })
const home = await mkdtemp(resolve(output, 'fixture-home-'))
const data = resolve(home, '.ratdesk')
await mkdir(data)
const fixtureFile = resolve(data, 'hosts.json')
await writeFile(fixtureFile, JSON.stringify([
  { name: 'Sample desktop', host: '192.0.2.16', port: 47777, relay: '', ident: '', mode: 'direct', platform: 'windows', password: 'TEST_ONLY_FAKE_VALUE' },
  { name: 'Sample relay', host: '', port: 47777, relay: 'relay.example.invalid:47780:TEST_ONLY_FAKE_RELAY', ident: 'DEMO-04', mode: 'relay', password: '' },
]))
let browser
try {
  browser = await chromium.launch({ channel: 'msedge', headless: true, timeout: 15000, args: ['--disable-background-networking', '--no-first-run'] })
  const context = await browser.newContext({ viewport: { width: 940, height: 620 }, colorScheme: 'light', reducedMotion: 'reduce', offline: true })
  context.setDefaultTimeout(10000)
  const external = []
  await context.route(/^https?:\/\//, route => { external.push(route.request().url()); return route.abort() })
  const page = await context.newPage()
  // Verify the real button interaction without altering the user's system clipboard.
  await page.addInitScript(() => {
    window.__copiedValues = []
    window.__copyFailure = false
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: {
      writeText: async value => {
        if (window.__copyFailure) throw Error('fixture clipboard denied')
        window.__copiedValues.push(value)
      }
    } })
  })
  const errors = []
  page.on('pageerror', e => errors.push(e.message))
  const preview = pathToFileURL(resolve('dist/preview.html')).href
  const bridge = createLocalHostBridge({ home })
  await attachLocalHost(page, preview, bridge)
  const row = name => page.locator('.device-row').filter({ hasText: name })
  const open = async () => {
    await page.goto(preview, { waitUntil: 'load', timeout: 15000 })
    await row('Sample desktop').waitFor()
    await page.waitForFunction(() => {
      const view = document.querySelector('.page')
      return view && Number(getComputedStyle(view).opacity) > .99 && !view.classList.contains('page-enter-active')
    }, undefined, { timeout: 3000 })
  }
  await open()
  assert.equal(await page.locator('.device-row').count(), 2)
  assert.equal(await page.locator('.device-row').getByText('未检测', { exact: true }).count(), 2)
  assert.equal(await page.getByRole('switch', { name: '仅在线' }).count(), 1)
  assert.ok(!(await page.locator('body').innerText()).includes('TEST_ONLY'))
  assert.equal(await page.getByRole('button', { name: '连接', exact: true }).isDisabled(), true)
  assert.equal(await page.locator('.sidebar-footer').count(), 0)
  assert.deepEqual(await page.evaluate(() => Object.keys(window.__RATDESK_LOCAL_BRIDGE__).sort()), ['openRepository', 'request', 'share'])
  await assert.rejects(page.evaluate(() => window.__ratdeskLocalInvoke('native', null)), /Unknown local command/)
  assert.equal(await page.getByText('打开原生窗口').count(), 0)
  await page.screenshot({ path: resolve(output, 'desktop-hostbook-940x620.png'), animations: 'disabled' })
  await page.getByRole('button', { name: '添加设备' }).click()
  await page.getByLabel('名称', { exact: true }).fill('Persisted sample')
  await page.getByLabel('IP / 主机名').fill('203.0.113.42')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await row('Persisted sample').waitFor()
  let stored = JSON.parse(await readFile(fixtureFile, 'utf8'))
  assert.equal(stored.length, 3)
  assert.equal(stored.find(device => device.name === 'Persisted sample').host, '203.0.113.42')
  await open()
  await row('Persisted sample').waitFor()
  await row('Persisted sample').click()
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  await page.getByLabel('名称', { exact: true }).fill('Renamed sample')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await row('Renamed sample').waitFor()
  stored = JSON.parse(await readFile(fixtureFile, 'utf8'))
  assert.equal(stored.some(device => device.name === 'Persisted sample'), false)
  page.once('dialog', dialog => dialog.accept())
  await page.getByRole('button', { name: '删除', exact: true }).click()
  await row('Renamed sample').waitFor({ state: 'detached' })
  stored = JSON.parse(await readFile(fixtureFile, 'utf8'))
  assert.equal(stored.length, 2)
  assert.equal(stored[0].password, 'TEST_ONLY_FAKE_VALUE')
  assert.equal(stored[1].relay, 'relay.example.invalid:47780:TEST_ONLY_FAKE_RELAY')
  await page.getByRole('button', { name: '本机共享', exact: true }).click()
  await page.getByRole('button', { name: '启动共享' }).waitFor()
  assert.equal(await page.getByRole('button', { name: '启动共享' }).isEnabled(), true)
  assert.equal(await page.getByText('未启动', { exact: true }).count(), 1)
  await page.getByRole('button', { name: '启动共享' }).click()
  await page.getByText('运行中', { exact: true }).waitFor()
  await page.getByText('等待远端连接', { exact: true }).waitFor()
  await page.getByText('未启用中继（使用 IP 直连）', { exact: true }).waitFor()
  bridge.setShareActivity(0, 'auth_failed')
  await page.getByText('等待远端连接 · 密码错误', { exact: true }).waitFor()
  bridge.setShareActivity(1, 'connected')
  await page.getByText('已认证连接 · 1', { exact: true }).waitFor()
  bridge.setShareActivity(0, 'disconnected')
  await page.getByText('等待远端连接', { exact: true }).waitFor()
  await page.getByText('192.0.2.10', { exact: true }).waitFor()
  assert.equal(await page.locator('.share-primary-ip').textContent(), '192.0.2.10')
  const primaryCopy = page.locator('.share-primary-copy')
  await primaryCopy.click()
  await primaryCopy.locator('.copy-feedback-label').getByText('已复制', { exact: true }).waitFor()
  assert.equal(await primaryCopy.getAttribute('data-copied'), 'true')
  assert.equal(await page.evaluate(() => window.__copiedValues.at(-1)), '192.0.2.10')
  await page.waitForFunction(() => document.querySelector('.share-primary-copy').dataset.copied === 'false', undefined, { timeout: 4000 })
  const addressesToggle = page.getByRole('button', { name: '其他地址' })
  assert.equal(await addressesToggle.getAttribute('aria-expanded'), 'false')
  assert.equal(await page.locator('#share-other-addresses').getAttribute('inert'), '')
  await addressesToggle.click()
  assert.equal(await addressesToggle.getAttribute('aria-expanded'), 'true')
  await page.getByText('Virtual adapter A', { exact: true }).waitFor()
  await page.getByText('198.51.100.20', { exact: true }).waitFor()
  const alternateCopy = page.locator('.share-other-row').filter({ hasText: '198.51.100.20' }).getByRole('button', { name: '复制 IP' })
  await alternateCopy.click()
  await alternateCopy.locator('.copy-feedback-label').getByText('已复制', { exact: true }).waitFor()
  assert.equal(await page.evaluate(() => window.__copiedValues.at(-1)), '198.51.100.20')
  await page.screenshot({ path: resolve(output, 'desktop-share-addresses-940x620.png'), animations: 'disabled' })
  await addressesToggle.click()
  assert.equal(await addressesToggle.getAttribute('aria-expanded'), 'false')
  assert.equal(await page.getByLabel('连接密码', { exact: true }).getAttribute('type'), 'password')
  await page.getByRole('button', { name: '显示密码' }).click()
  assert.equal(await page.getByLabel('连接密码', { exact: true }).getAttribute('type'), 'text')
  await page.getByRole('button', { name: '隐藏密码' }).click()
  assert.equal(await page.getByLabel('连接密码', { exact: true }).getAttribute('type'), 'password')
  const secretCopy = page.getByRole('button', { name: '复制密码' })
  await secretCopy.click()
  await secretCopy.locator('.copy-feedback-label').getByText('已复制', { exact: true }).waitFor()
  assert.equal(await page.evaluate(() => window.__copiedValues.at(-1)), 'TEST_FIXTURE_ONLY')
  await page.setViewportSize({ width: 390, height: 620 })
  // Resize acknowledgement can precede the media-query layout pass. Observe the
  // actual compact sidebar and content geometry, not a fixed sleep.
  await page.waitForFunction(() => matchMedia('(max-width: 520px)').matches &&
    getComputedStyle(document.querySelector('.app-shell')).gridTemplateColumns.startsWith('66px ') &&
    document.querySelector('.share-secret').parentElement.clientWidth >= 250, undefined, { timeout: 3000 })
  const narrowSecret = await page.locator('.share-secret').evaluate(el => ({
    width: el.clientWidth, scroll: el.scrollWidth,
    children: [...el.children].map(child => ({ tag: child.tagName, class: child.className,
      width: child.clientWidth, scroll: child.scrollWidth, left: child.getBoundingClientRect().left - el.getBoundingClientRect().left,
      right: child.getBoundingClientRect().right - el.getBoundingClientRect().left })),
    parentWidth: el.parentElement.clientWidth
  }))
  assert.ok(narrowSecret.scroll <= narrowSecret.width + 1, JSON.stringify(narrowSecret))
  await page.screenshot({ path: resolve(output, 'desktop-copy-feedback-390x620.png'), animations: 'allow' })
  await page.setViewportSize({ width: 940, height: 620 })
  await page.evaluate(() => window.__copyFailure = true)
  await primaryCopy.click()
  await page.getByRole('alert').getByText('无法复制 IP', { exact: true }).waitFor()
  assert.equal(await primaryCopy.getAttribute('data-copied'), 'false')
  await page.evaluate(() => window.__copyFailure = false)
  await page.getByRole('button', { name: '停止共享' }).click()
  await page.getByText('未启动', { exact: true }).waitFor()
  assert.equal(await page.locator('.share-secret').count(), 0)
  assert.equal(await page.locator('.share-custom-password').inputValue(), '')
  assert.equal(await page.getByText('打开原生窗口').count(), 0)
  await page.screenshot({ path: resolve(output, 'desktop-share-940x620.png'), animations: 'disabled' })
  await page.getByRole('button', { name: '设置', exact: true }).click()
  await page.getByRole('radio', { name: 'English' }).waitFor()
  const repo = page.getByRole('link', { name: 'flyingsprialrat/ratdesk' })
  assert.equal(await repo.getAttribute('href'), 'https://github.com/flyingsprialrat/ratdesk')
  await repo.click()
  await page.waitForFunction(() => window.__RATDESK_LOCAL_BRIDGE__.openRepository !== undefined)
  assert.equal(bridge.repositoryOpenCount(), 1)
  await page.getByRole('radio', { name: 'English' }).check()
  await page.getByRole('heading', { name: 'Settings', exact: true }).waitFor()
  await page.reload({ waitUntil: 'load' })
  await page.getByRole('heading', { name: 'Devices', exact: true }).waitFor()
  assert.deepEqual(errors, [])
  assert.deepEqual(external, [])
  console.log('PASS: desktop mode through real Python stdin/stdout in isolated home, file persistence/reload/rename/delete, redaction, no external requests and no native session launch.')
  await context.close()
} finally {
  await browser?.close()
  await rm(home, { recursive: true, force: true })
}
