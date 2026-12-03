// Build a self-contained file:// preview; no Vite dev/preview server is started.
import { readFile, writeFile } from 'node:fs/promises'
import { resolve, dirname } from 'node:path'
const target = resolve('dist/index.html')
let html = await readFile(target, 'utf8')
for (const match of [...html.matchAll(/<script\b[^>]*\bsrc="([^"]+)"[^>]*><\/script>/g)]) {
  const script = await readFile(resolve(dirname(target), match[1]), 'utf8')
  html = html.replace(match[0], () => '<script type="module">' + script.replace(/<\/script/gi, '<\\/script') + '</script>')
}
for (const match of [...html.matchAll(/<link\b[^>]*\brel="stylesheet"[^>]*\bhref="([^"]+)"[^>]*>/g)]) {
  const css = await readFile(resolve(dirname(target), match[1]), 'utf8')
  html = html.replace(match[0], () => '<style>' + css.replace(/<\/style/gi, '<\\/style') + '</style>')
}
if (/<script\b[^>]*\bsrc=|<link\b[^>]*\brel="(?:stylesheet|modulepreload)"/.test(html)) throw Error('Preview still references a separate asset')
await writeFile(resolve('dist/preview.html'), html)
console.log('Offline preview: dist/preview.html')
