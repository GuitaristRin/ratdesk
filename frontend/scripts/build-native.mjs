import { spawnSync } from 'node:child_process'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
const frontend = fileURLToPath(new URL('../', import.meta.url))
const native = resolve(frontend, 'native')
const publish = process.argv.includes('--staged') ? 'publish-next' : 'publish'
function run(file, args, cwd = frontend, env = process.env) {
  const result = spawnSync(file, args, { cwd, env, stdio: 'inherit', windowsHide: true, shell: false })
  if (result.error || result.status !== 0) throw Error(result.error?.message ?? `Command failed: ${file} (${result.status})`)
}
run(process.execPath, ['node_modules/vue-tsc/bin/vue-tsc.js', '--noEmit'])
run(process.execPath, ['node_modules/vite/bin/vite.js', 'build'])
run('dotnet', ['publish', 'RatDesk.Native.csproj', '-c', 'Release', '-r', 'win-x64', '--self-contained', 'false', '-o', publish,
  '--source', 'https://api.nuget.org/v3/index.json'], native, {
  ...process.env, DOTNET_CLI_HOME: resolve(native,'.dotnet'), NUGET_PACKAGES: resolve(native,'.nuget'),
  DOTNET_NOLOGO: '1', DOTNET_SKIP_FIRST_TIME_EXPERIENCE: '1', DOTNET_CLI_TELEMETRY_OPTOUT: '1',
})
console.log('Native application: ' + resolve(native, publish, 'RatDesk.exe'))
