import { readFile, writeFile, mkdir } from 'node:fs/promises'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'
const root = fileURLToPath(new URL('../', import.meta.url))
const source = resolve(root, 'assets/ratdesk.svg')
const svg = await readFile(source, 'utf8')
const sizes = [16, 24, 32, 48, 64, 128, 256]
const images = []
const browser = await chromium.launch({ channel: 'msedge', headless: true, timeout: 15000, args: ['--disable-background-networking', '--no-first-run'] })
try {
  const context = await browser.newContext({ deviceScaleFactor: 1, offline: true })
  await context.route(/^https?:\/\//, route => route.abort())
  const page = await context.newPage()
  for (const size of sizes) {
    await page.setViewportSize({ width: size, height: size })
    await page.setContent('<style>html,body{margin:0;padding:0;overflow:hidden;background:transparent}svg{display:block;width:100vw;height:100vh}</style>' + svg)
    images.push(await page.screenshot({ omitBackground: true, animations: 'disabled' }))
  }
  await context.close()
} finally { await browser.close() }
// Multi-resolution PNG-backed Windows icon. Dimensions of 256 are encoded as zero.
const header = Buffer.alloc(6 + 16 * sizes.length)
header.writeUInt16LE(1, 2)
header.writeUInt16LE(sizes.length, 4)
let offset = header.length
for (let i = 0; i < sizes.length; i++) {
  const p = 6 + i * 16
  header[p] = header[p + 1] = sizes[i] === 256 ? 0 : sizes[i]
  header.writeUInt16LE(1, p + 4)
  header.writeUInt16LE(32, p + 6)
  header.writeUInt32LE(images[i].length, p + 8)
  header.writeUInt32LE(offset, p + 12)
  offset += images[i].length
}
const ico = Buffer.concat([header, ...images])
await writeFile(resolve(root, 'assets/ratdesk.ico'), ico)
await writeFile(resolve(root, 'assets/ratdesk.png'), images.at(-1))
console.log('Generated 7-resolution RatDesk icon and 256px preview')
