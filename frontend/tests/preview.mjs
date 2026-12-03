import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { chromium } from 'playwright-core'

const output = resolve('../.artifacts/ratdesk-ui')
await mkdir(output, { recursive: true })
const browser = await chromium.launch({ channel: 'msedge', headless: true, timeout: 15000, args: ['--disable-background-networking', '--no-first-run'] })
try {
  const context = await browser.newContext({ viewport: { width: 940, height: 620 }, colorScheme: 'light', reducedMotion: 'reduce', offline: true })
  context.setDefaultTimeout(10000)
  const external = []
  await context.route(/^https?:\/\//, route => {
    external.push(route.request().url())
    return route.abort()
  })
  const page = await context.newPage()
  const errors = []
  page.on('pageerror', error => errors.push(error.message))
  const open = () => page.goto(pathToFileURL(resolve('dist/preview.html')).href, { waitUntil: 'load', timeout: 15000 })
  const row = (name) => page.locator('.device-row').filter({ hasText: name })
  const waitCount = count => page.waitForFunction(count => document.querySelectorAll('.device-row').length === count, count, { timeout: 3000 })
  const waitStatus = (text) => page.locator('.connection-status strong').getByText(text, { exact: true }).waitFor()
  await open()
  await row('Desktop').waitFor()
  await waitCount(4)
  assert.equal(await page.locator('.device-row').count(), 4)
  assert.equal(await row('Desktop').getAttribute('aria-pressed'), 'true')
  assert.equal(await page.locator('.app-shell').evaluate(el => getComputedStyle(el).gridTemplateColumns.split(' ')[0]), '176px')
  await page.waitForFunction(() => {
    const view = document.querySelector('.page')
    return view && Number(getComputedStyle(view).opacity) > .99 && !view.classList.contains('page-enter-active')
  }, undefined, { timeout: 3000 })
  await page.screenshot({ path: resolve(output, 'after-940x620.png'), animations: 'disabled' })

  // Search and online filter must change actual device rows, not just a label.
  const search = page.getByRole('searchbox', { name: '搜索设备名称或地址' })
  async function assertFocusFrame(name) {
    const field = page.locator('.search-field')
    const list = page.locator('.device-list')
    const before = await field.boundingBox()
    const listBefore = await list.boundingBox()
    assert.ok(before && listBefore)
    await search.focus()
    await page.waitForFunction(() => {
      const style = getComputedStyle(document.querySelector('.search-field'))
      return style.boxShadow.includes('inset') && style.boxShadow.includes('2px') && style.outlineStyle === 'none'
    }, undefined, { timeout: 3000 })
    const after = await field.boundingBox()
    assert.deepEqual(after, before)
    assert.deepEqual(await list.boundingBox(), listBefore)
    assert.ok(after.y + after.height < listBefore.y, 'focused field must not overlap device list')
    await page.screenshot({ path: resolve(output, name), animations: 'disabled' })
    await search.evaluate(el => el.blur())
  }
  await assertFocusFrame('search-focus-940x620.png')
  await search.fill('192.0.2.24')
  await row('Laptop').waitFor()
  await waitCount(1)
  assert.equal(await page.locator('.device-row').count(), 1)
  await search.fill('no-such-device')
  await page.getByText('没有匹配的设备', { exact: true }).waitFor()
  await search.fill('')
  await page.getByRole('switch', { name: '仅在线' }).click()
  await row('Linux workstation').waitFor({ state: 'detached' })
  await waitCount(2)
  assert.equal(await page.locator('.device-row').count(), 2)
  await page.getByRole('switch', { name: '仅在线' }).click()

  // Select, connect and disconnect. Offline selection cannot connect.
  await row('Linux workstation').click()
  await waitStatus('设备离线')
  assert.equal(await page.getByRole('button', { name: '模拟连接' }).isDisabled(), true)
  await row('Laptop').click()
  assert.equal(await row('Laptop').getAttribute('aria-pressed'), 'true')
  await page.getByRole('button', { name: '模拟连接' }).click()
  await waitStatus('已连接（模拟）')
  await row('Desktop').click()
  assert.equal(await page.getByRole('button', { name: '模拟连接' }).isDisabled(), true)
  await page.getByRole('button', { name: '断开当前连接' }).click()
  await page.getByRole('button', { name: '模拟连接' }).click()
  await waitStatus('已连接（模拟）')
  await page.getByRole('button', { name: '模拟断开连接' }).click()
  await waitStatus('等待连接')

  // Add a host through the built file's real form; then edit and remove it.
  await page.getByRole('button', { name: '添加设备' }).click()
  await page.getByRole('dialog').waitFor()
  await page.getByLabel('名称', { exact: true }).fill('UI test')
  await page.getByLabel('IP / 主机名').fill('203.0.113.22')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await row('UI test').waitFor()
  assert.equal(await row('UI test').getAttribute('aria-pressed'), 'true')
  await waitCount(5)
  assert.equal(await page.locator('.device-row').count(), 5)
  await page.getByRole('button', { name: '编辑', exact: true }).click()
  await page.getByLabel('名称', { exact: true }).fill('UI edited')
  await page.getByRole('button', { name: '保存', exact: true }).click()
  await row('UI edited').waitFor()
  page.once('dialog', dialog => dialog.accept())
  await page.getByRole('button', { name: '删除', exact: true }).click()
  await row('UI edited').waitFor({ state: 'detached' })
  await waitCount(4)
  assert.equal(await page.locator('.device-row').count(), 4)

  // Navigation, bilingual transition and isolated mock sharing (no real service).
  await page.getByRole('button', { name: '本机共享', exact: true }).click()
  await page.getByRole('button', { name: '启动共享' }).waitFor()
  await page.getByLabel('端口', { exact: true }).fill('0')
  await page.getByRole('button', { name: '启动共享' }).click()
  await page.getByRole('alert').getByText('请输入 1–65535 之间的端口').waitFor()
  await page.getByLabel('端口', { exact: true }).fill('47778')
  await page.getByRole('button', { name: '启动共享' }).click()
  await waitStatus('已启动（模拟）')
  assert.equal(await page.getByLabel('端口', { exact: true }).isDisabled(), true)
  await page.getByRole('button', { name: '设备', exact: true }).click()
  await row('Desktop').waitFor()
  await page.getByRole('button', { name: '本机共享', exact: true }).click()
  await waitStatus('已启动（模拟）')
  await page.getByRole('button', { name: '停止共享' }).click()
  await waitStatus('未启动')
  await page.getByRole('button', { name: '设置', exact: true }).click()
  await page.getByRole('radio', { name: 'English' }).check()
  await page.getByRole('heading', { name: 'Settings', exact: true }).waitFor()
  await page.getByRole('radio', { name: '简体中文' }).check()
  await page.getByRole('heading', { name: '设置', exact: true }).waitFor()

  // Narrow viewport checks actual scroll width, list and editor.
  await page.setViewportSize({ width: 390, height: 620 })
  await open()
  await row('Desktop').waitFor()
  assert.equal(await page.locator('.app-shell').evaluate(el => getComputedStyle(el).gridTemplateColumns.split(' ')[0]), '66px')
  assert.equal(await page.locator('.page-container').evaluate(el => el.scrollWidth <= el.clientWidth + 1), true)
  assert.equal(await page.locator('html').evaluate(el => el.scrollWidth <= el.clientWidth + 1), true)
  await page.waitForFunction(() => {
    const view = document.querySelector('.page')
    return view && Number(getComputedStyle(view).opacity) > .99 && !view.classList.contains('page-enter-active')
  }, undefined, { timeout: 3000 })
  await page.screenshot({ path: resolve(output, 'after-390x620.png'), animations: 'disabled' })
  await assertFocusFrame('search-focus-390x620.png')
  await page.getByRole('button', { name: '添加设备' }).click()
  const dialog = page.getByRole('dialog')
  await dialog.waitFor()
  const bounds = await dialog.boundingBox()
  assert.ok(bounds && bounds.x >= 0 && bounds.x + bounds.width <= 390)
  await page.screenshot({ path: resolve(output, 'editor-390x620.png'), animations: 'disabled' })
  assert.deepEqual(errors, [])
  assert.deepEqual(external, [])

  // Optional original prototype, rendered at the exact desktop viewport only.
  if (process.env.RATDESK_BEFORE_HTML) {
    const before = await context.newPage({ viewport: { width: 940, height: 620 } })
    await before.setViewportSize({ width: 940, height: 620 })
    await before.goto(pathToFileURL(resolve(process.env.RATDESK_BEFORE_HTML)).href, { waitUntil: 'load', timeout: 15000 })
    await before.locator('body').waitFor()
    await before.screenshot({ path: resolve(output, 'before-940x620.png'), animations: 'disabled' })
    await before.close()
  }
  console.log('PASS: file:// preview, select/search/filter, offline, connect/disconnect/active guard, add/edit/delete, language/navigation, 390px layout; no HTTP requests or page errors.')
  await context.close()
} finally {
  await browser.close()
}
