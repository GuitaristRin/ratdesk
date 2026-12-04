import assert from 'node:assert/strict'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { chromium } from 'playwright-core'
const browser = await chromium.launch({ channel: 'msedge', headless: true, timeout: 15000, args: ['--disable-background-networking'] })
try {
  const context = await browser.newContext({ viewport: { width: 940, height: 620 }, colorScheme: 'dark', reducedMotion: 'no-preference', offline: true })
  context.setDefaultTimeout(6000)
  await context.route(/^https?:\/\//, route => route.abort())
  const page = await context.newPage()
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: {
      writeText: async () => {}
    } })
  })
  await page.goto(pathToFileURL(resolve('dist/preview.html')).href, { waitUntil: 'load', timeout: 15000 })
  const row = name => page.locator('.device-row').filter({ hasText: name })
  await row('Desktop').waitFor()
  await page.waitForFunction(() => !document.querySelector('.page-enter-active, .status-text-enter-active, .status-text-leave-active'))
  assert.equal(await page.locator('html').evaluate(el => getComputedStyle(el).getPropertyValue('--background').trim()), '#111113')
  // Observe actual transition lifecycle, not a screenshot or a hardcoded duration check.
  await page.evaluate(() => {
    window.__motionObserved = []
    document.addEventListener('transitionrun', event => {
      const el = event.target
      for (const name of ['nav-highlight','device-highlight','page','delay-reveal','language-highlight','status-text-enter-active','status-text-leave-active','device-dialog','action-icon-enter-active','copy-feedback-enter-active','search-field']) {
        if (el.classList?.contains(name)) window.__motionObserved.push(name + ':' + event.propertyName)
      }
    }, true)
    document.addEventListener('animationstart', event => {
      if (event.animationName === 'secret-value-in') window.__motionObserved.push('secret-value-in')
    }, true)
    const shell = document.querySelector('.app-shell')
    new MutationObserver(() => {
      if (shell.classList.contains('locale-changing')) window.__motionObserved.push('locale-changing')
    }).observe(shell, { attributes: true, attributeFilter: ['class'] })
  })
  const motion = key => page.waitForFunction(key => window.__motionObserved.some(item => item.startsWith(key)), key, { timeout: 5000 })
  const search = page.getByRole('searchbox', { name: '搜索设备名称或地址' })
  await search.focus()
  await motion('search-field:box-shadow')
  await page.waitForFunction(() => {
    const css = getComputedStyle(document.querySelector('.search-field'))
    return css.boxShadow.includes('inset') && css.boxShadow.includes('2px') && css.outlineStyle === 'none'
  })
  await search.evaluate(el => el.blur())
  await page.getByRole('button', { name: '设置', exact: true }).click()
  await page.getByRole('radio', { name: 'English' }).waitFor()
  await motion('nav-highlight:transform')
  await motion('page:')
  await page.waitForFunction(() => Math.abs(new DOMMatrix(getComputedStyle(document.querySelector('.nav-highlight')).transform).m42 - 92) < 1)
  await page.getByRole('radio', { name: 'English' }).check()
  await page.getByRole('heading', { name: 'Settings', exact: true }).waitFor()
  await motion('locale-changing')
  await motion('language-highlight:transform')
  await page.getByRole('radio', { name: '简体中文' }).check()
  await page.getByRole('heading', { name: '设置', exact: true }).waitFor()
  await page.getByRole('button', { name: '设备', exact: true }).click()
  await row('Laptop').waitFor()
  await row('Laptop').click()
  await motion('device-highlight:transform')
  await page.waitForFunction(() => Math.abs(new DOMMatrix(getComputedStyle(document.querySelector('.device-highlight')).transform).m42 - 58) < 1)

  // Dusk's original dock spring: the fixed slot grows the icon without moving adjacent text.
  const slot = page.locator('.dock-toggle-slot')
  const bounds = await slot.boundingBox()
  assert.ok(bounds)
  await page.mouse.move(220, 46)
  await page.waitForFunction(() => parseFloat(getComputedStyle(document.querySelector('.dock-toggle')).width) <= 37)
  await page.mouse.move(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2)
  await page.waitForFunction(() => parseFloat(getComputedStyle(document.querySelector('.dock-toggle')).width) >= 50, undefined, { timeout: 3000 })
  const after = await slot.boundingBox()
  assert.ok(after && Math.abs(after.x - bounds.x) < 1 && Math.abs(after.width - bounds.width) < 1)
  await page.getByRole('button', { name: '模拟连接' }).click()
  await page.locator('.connection-status').getByText('已连接（模拟）', { exact: true }).waitFor()
  await motion('status-text-enter-active:')
  await page.getByRole('button', { name: '模拟断开连接' }).click()
  await page.locator('.connection-status').getByText('等待连接', { exact: true }).waitFor()

  // Dusk's direct/relay field reveal and the original Reka switch.
  await page.getByRole('button', { name: '添加设备' }).click()
  await page.getByRole('dialog').waitFor()
  await page.getByLabel('连接模式').selectOption('relay')
  await motion('delay-reveal:')
  assert.equal(await page.locator('#device-host').isDisabled(), true)
  assert.equal(await page.locator('#device-relay').isEnabled(), true)
  await page.getByRole('button', { name: '取消', exact: true }).click()
  await page.getByRole('dialog').waitFor({ state: 'hidden' })
  const online = page.getByRole('switch', { name: '仅在线' })
  await online.click()
  await row('Linux workstation').waitFor({ state: 'detached' })
  assert.equal(await online.getAttribute('data-state'), 'checked')
  await page.getByRole('button', { name: '本机共享', exact: true }).click()
  const start = page.getByRole('button', { name: '启动共享' })
  await start.waitFor()
  assert.equal(await start.evaluate(el => getComputedStyle(el).borderRadius), '50%')
  const shareSlot = page.locator('.share-status .dock-toggle-slot')
  const shareBounds = await shareSlot.boundingBox()
  assert.ok(shareBounds)
  await page.mouse.move(220, 46)
  await page.waitForFunction(() => parseFloat(getComputedStyle(document.querySelector('.share-status .dock-toggle')).width) <= 37)
  await page.mouse.move(shareBounds.x + shareBounds.width / 2, shareBounds.y + shareBounds.height / 2)
  await page.waitForFunction(() => parseFloat(getComputedStyle(document.querySelector('.share-status .dock-toggle')).width) >= 50)
  await start.click()
  await page.getByRole('button', { name: '停止共享' }).waitFor()
  await page.getByRole('button', { name: '显示密码' }).click()
  await motion('secret-value-in')
  await motion('action-icon-enter-active:')
  assert.equal(await page.getByLabel('连接密码', { exact: true }).getAttribute('type'), 'text')
  const count = await page.evaluate(() => window.__motionObserved.filter(x => x === 'secret-value-in').length)
  await page.getByRole('button', { name: '隐藏密码' }).click()
  assert.equal(await page.getByLabel('连接密码', { exact: true }).getAttribute('type'), 'password')
  await page.waitForFunction(count => window.__motionObserved.filter(x => x === 'secret-value-in').length > count, count)
  const copy = page.getByRole('button', { name: '复制密码' })
  await copy.click()
  await copy.locator('.copy-feedback-label').waitFor()
  await motion('copy-feedback-enter-active:')
  await page.waitForFunction(() => document.querySelector('.share-secret .copy-button').dataset.copied === 'false')
  await page.getByRole('button', { name: '停止共享' }).click()
  await page.getByText('未启动', { exact: true }).waitFor()
  console.log('PASS: Dusk navigation, dark palette, device and share dock springs, secret reveal/mask, copy icon and text transitions.')
  await context.close()
} finally { await browser.close() }
