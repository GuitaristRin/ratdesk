import assert from 'node:assert/strict'
import { EventEmitter } from 'node:events'
import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { deflateSync } from 'node:zlib'
import { chromium } from 'playwright-core'
import { attachLocalHost, createLocalHostBridge } from '../scripts/local-host.mjs'

const output = resolve('../.artifacts/ratdesk-ui/full-suite')
await mkdir(output,{recursive:true})
const home = await mkdtemp(resolve(output,'fixture-'))
await mkdir(resolve(home,'.ratdesk'))
await writeFile(resolve(home,'.ratdesk/hosts.json'),JSON.stringify([{name:'Fixture desktop',host:'192.0.2.25',port:47777,mode:'direct',platform:'windows',relay:'',ident:'',password:''}]))
const bridge = createLocalHostBridge({home})
const bus = new EventEmitter()
const actions = []
const ok = data => ({ok:true,...data})
let session={activeId:null,caps:{}}
let files=[{n:'Documents',d:true,s:0,m:1700000000},{n:'fixture.txt',d:false,s:128,m:1700000000}]
let cwd='C:\\Fixture'
let sentFrame=false
let viewOnly=true
const width=320,height=180
const buf=Buffer.alloc(width*height*4)
for(let y=0;y<height;y++)for(let x=0;x<width;x++){
  const i=(y*width+x)*4;buf[i]=x%90+35;buf[i+1]=y%90+25;buf[i+2]=55;buf[i+3]=0
}
const frame={width,height,x:0,y:0,w:width,h:height,pixels:deflateSync(buf).toString('base64')}
function seen(op,predicate=()=>true) {
  const prior=actions.find(x=>x.op===op&&predicate(x))
  if(prior)return Promise.resolve(prior)
  return new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>{bus.removeListener('action',listener);reject(Error('missing '+op))},5000)
    function listener(value){if(value.op===op&&predicate(value)){clearTimeout(timer);bus.removeListener('action',listener);resolve(value)}}
    bus.on('action',listener)
  })
}
bridge.session=async req=>{
  // Credentials are fictional fixtures only. No network, local files, clipboard or OS input are accessed.
  actions.push({...req,password:req.password?'TEST_FIXTURE_REDACTED':undefined})
  bus.emit('action',actions[actions.length-1])
  switch(req.op){
    case 'status': return ok({state:session})
    case 'probe':return ok({online:{'Fixture desktop':true}})
    case 'connect':
      if(req.password!=='TEST_ONLY_UI')return {ok:false,error:'auth_failed'}
      if(req.fingerprint!=='a'.repeat(64))return {ok:false,error:'trust_required',fingerprint:'a'.repeat(64)}
      session={activeId:req.id,caps:{desktop:true,screen:true,clip:true,exec:true},version:'1.18',cwd}
      return ok({state:session})
    case 'disconnect':session={activeId:null,caps:{}};return ok({state:session})
    case 'files':
      if(req.path==='Documents')cwd='C:\\Fixture\\Documents'
      if(req.path==='..')cwd='C:\\Fixture'
      return ok({cwd,entries:cwd.endsWith('Documents')?[]:files})
    case 'mkdir':files.push({n:req.path,d:true,s:0,m:1700000000});return ok({})
    case 'delete':files=files.filter(x=>!req.paths.includes(x.n));return ok({count:req.paths.length})
    case 'download':case 'upload':case 'upload_folder':case 'upload_drop':return ok({count:1})
    case 'terminal':return ok({out:'fixture command output',err:'',code:0,elapsed:.01})
    case 'speed':return ok({down:23.4,up:12.3})
    case 'clip_get':case 'clip_set':case 'save_screen':case 'wake':return ok({})
    case 'info':return ok({info:{ok:true,host:'Fixture host',cpu:8,mem_free:1048576,caps:{desktop:true}}})
    case 'screen':return ok({png:'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAACklEQVR4nGNgAAAAAgABSK+kcQAAAABJRU5ErkJggg=='})
    case 'desktop_start':sentFrame=false;viewOnly=true;return ok({quality:'auto',monitors:[{w:width,h:height,primary:true},{w:640,h:360}]})
    case 'desktop_frame':{const next=sentFrame?null:frame;sentFrame=true;return ok({frame:next,rtt:12,cursor:'arrow',paused:false})}
    case 'desktop_control':if(req.action==='view')viewOnly=req.viewOnly;return ok({})
    case 'desktop_input':assert.equal(viewOnly,false);return ok({})
    case 'desktop_stop':return ok({})
    default:return {ok:false,error:'invalid'}
  }
}
let shareState={running:false,port:47777}
bridge.share=async req=>{
  actions.push(req);bus.emit('action',req)
  if(req.op==='start')shareState={running:true,port:req.port,ips:['192.0.2.10'],ident:'DEMO-01',password:'TEST_ONLY_SHARE_SECRET',relayEnabled:!!req.relay,relayState:req.relay?'ready':undefined,clients:0,lastEvent:'waiting'}
  if(req.op==='stop')shareState={running:false,port:shareState.port}
  return ok({state:shareState})
}
let browser
try{
  browser=await chromium.launch({channel:'msedge',headless:true,timeout:15000,args:['--disable-background-networking','--no-first-run']})
  const context=await browser.newContext({viewport:{width:940,height:620},colorScheme:'dark',reducedMotion:'reduce',offline:true})
  context.setDefaultTimeout(10000)
  const external=[]
  await context.route(/^https?:\/\//,r=>{external.push(r.request().url());return r.abort()})
  const page=await context.newPage()
  const errors=[];page.on('pageerror',e=>errors.push(e.message))
  const url=pathToFileURL(resolve('dist/preview.html')).href
  await attachLocalHost(page,url,bridge)
  await page.goto(url,{waitUntil:'load',timeout:15000})
  await page.locator('.device-row').filter({hasText:'Fixture desktop'}).waitFor()
  const action=name=>page.locator('.action-grid').getByRole('button',{name,exact:true})
  const panel=page.locator('.remote-dialog[open]')
  const close=async()=>{await panel.getByRole('button',{name:'关闭',exact:true}).click();await panel.waitFor({state:'hidden'})}
  assert.equal(await page.getByRole('button',{name:'连接',exact:true}).isEnabled(),true)
  assert.equal(await action('远程桌面').isDisabled(),true)
  const deviceRow=page.locator('.device-row').filter({hasText:'Fixture desktop'})
  await deviceRow.click()
  await page.locator('.connect-dialog[open]').waitFor()
  assert.equal(actions.filter(x=>x.op==='connect').length,0)
  await page.locator('.connect-dialog').getByRole('button',{name:'取消',exact:true}).click()
  await page.locator('.connect-dialog[open]').waitFor({state:'hidden'})
  assert.equal(await deviceRow.getAttribute('aria-pressed'),'true')
  await deviceRow.click()
  await page.locator('#connect-password').fill('TEST_ONLY_UI')
  await page.locator('.connect-dialog').getByRole('button',{name:'连接',exact:true}).click()
  await page.getByText('首次连接',{exact:true}).waitFor()
  assert.equal(actions.filter(x=>x.op==='desktop_start').length,0)
  await page.screenshot({path:resolve(output,'connection-trust.png'),animations:'disabled'})
  await page.setViewportSize({width:390,height:620})
  await page.waitForFunction(()=>matchMedia('(max-width: 520px)').matches && document.querySelector('.connect-dialog').getBoundingClientRect().right<=innerWidth,undefined,{timeout:3000})
  assert.ok(await page.locator('.connect-dialog').evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  await page.screenshot({path:resolve(output,'connection-trust-390.png'),animations:'disabled'})
  await page.setViewportSize({width:940,height:620})
  await page.getByRole('button',{name:'信任并连接'}).click()
  await page.locator('.connection-status strong').filter({hasText:/^已连接$/}).waitFor()
  assert.equal(await page.locator('.device-row .device-state').textContent(),'已连接')
  // Connection success must open and paint the viewer, without another click.
  await panel.locator('canvas').waitFor()
  await page.waitForFunction(()=>document.querySelector('canvas')?.width===320&&document.querySelector('canvas')?.getContext('2d').getImageData(0,0,1,1).data[0]===55,undefined,{timeout:8000})
  assert.equal(await panel.getByRole('button',{name:'仅查看',exact:true}).isEnabled(),true)
  await close()
  await seen('desktop_stop')
  const connects=actions.filter(x=>x.op==='connect').length
  await deviceRow.click()
  await panel.locator('canvas').waitFor()
  assert.equal(actions.filter(x=>x.op==='connect').length,connects)
  await close()
  assert.equal(await action('远程桌面').isEnabled(),true)
  await page.screenshot({path:resolve(output,'connected-devices.png'),animations:'disabled'})

  await action('文件管理').click()
  await panel.locator('.remote-file-row').filter({hasText:'fixture.txt'}).waitFor()
  await panel.locator('.remote-file-row').filter({hasText:'Documents'}).dblclick()
  await panel.getByText('文件夹为空',{exact:true}).waitFor()
  await panel.getByRole('button',{name:'上级目录'}).click()
  await panel.locator('.remote-file-row').filter({hasText:'fixture.txt'}).click()
  await panel.getByRole('button',{name:'下载',exact:true}).click()
  await panel.getByText('传输完成',{exact:true}).waitFor()
  assert.ok(await seen('download',x=>x.paths[0]==='fixture.txt'))
  await panel.getByPlaceholder('新文件夹名称').fill('NewFolder')
  await panel.getByRole('button',{name:'新建文件夹',exact:true}).click()
  await panel.locator('.remote-file-row').filter({hasText:'NewFolder'}).waitFor()
  await page.screenshot({path:resolve(output,'files.png'),animations:'disabled'})
  await page.setViewportSize({width:390,height:620})
  await page.waitForFunction(()=>matchMedia('(max-width:520px)').matches&&document.querySelector('.remote-dialog').getBoundingClientRect().right<=innerWidth,undefined,{timeout:3000})
  assert.ok(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth+1))
  await page.screenshot({path:resolve(output,'files-390.png'),animations:'disabled'})
  await page.setViewportSize({width:940,height:620})
  await panel.locator('.remote-file-row').filter({hasText:'NewFolder'}).click()
  page.once('dialog',d=>d.accept())
  await panel.getByRole('button',{name:'删除',exact:true}).click()
  await panel.locator('.remote-file-row').filter({hasText:'NewFolder'}).waitFor({state:'detached'})
  page.once('dialog',d=>d.accept())
  await panel.getByRole('button',{name:'上传文件',exact:true}).click()
  await panel.getByText('传输完成',{exact:true}).waitFor()
  const drop=await page.evaluateHandle(()=>{const data=new DataTransfer();data.items.add(new File(['fixture'],'dropped.txt'));return data})
  await panel.locator('.remote-files').dispatchEvent('drop',{dataTransfer:drop})
  await seen('upload_drop',x=>x.names[0]==='dropped.txt')
  await panel.getByText('传输完成',{exact:true}).waitFor()
  await drop.dispose()
  await close()

  await action('命令行').click()
  await panel.getByLabel('命令',{exact:true}).fill('fixture command')
  await panel.getByRole('button',{name:'执行',exact:true}).click()
  await panel.getByText(/fixture command output/).waitFor()
  await page.screenshot({path:resolve(output,'terminal.png'),animations:'disabled'})
  await close()

  await action('速度测试').click()
  await panel.getByRole('button',{name:'开始测速'}).click()
  await panel.getByText('23.4 MB/s',{exact:true}).waitFor()
  await panel.getByText('12.3 MB/s',{exact:true}).waitFor()
  await close()
  await action('系统信息').click()
  await panel.getByText('Fixture host',{exact:true}).waitFor()
  await close()
  await action('远端剪贴板 → 本机').click()
  await panel.getByText('已复制到本机剪贴板',{exact:true}).waitFor()
  await close()
  await action('本机剪贴板 → 远端').click()
  await panel.getByText('已发送到远端剪贴板',{exact:true}).waitFor()
  await close()
  await action('保存截图').click()
  await panel.locator('img').waitFor()
  await panel.getByRole('button',{name:'保存',exact:true}).click()
  await panel.getByText('截图已保存',{exact:true}).waitFor()
  await close()

  await action('远程桌面').click()
  const canvas=panel.locator('canvas')
  await canvas.waitFor()
  await page.waitForFunction(()=>document.querySelector('canvas')?.width===320&&document.querySelector('canvas')?.getContext('2d').getImageData(0,0,1,1).data[0]===55,undefined,{timeout:8000})
  assert.equal(await panel.getByRole('button',{name:'仅查看',exact:true}).isEnabled(),true)
  await canvas.click()
  assert.equal(actions.filter(x=>x.op==='desktop_input').length,0)
  await panel.getByRole('button',{name:'仅查看',exact:true}).click()
  await panel.getByRole('button',{name:'控制已开启',exact:true}).waitFor()
  await canvas.click({position:{x:30,y:20}})
  await page.keyboard.press('A')
  assert.ok(await seen('desktop_input',x=>x.events.some(e=>e.op==='kd'&&e.vk===65)))
  await panel.getByLabel('画质',{exact:true}).selectOption('eco')
  await seen('desktop_control',x=>x.action==='quality'&&x.quality==='eco')
  await panel.getByLabel('显示器',{exact:true}).selectOption('1')
  await seen('desktop_control',x=>x.action==='monitor'&&x.index===1)
  await page.screenshot({path:resolve(output,'desktop.png'),animations:'disabled'})
  await page.setViewportSize({width:390,height:620})
  await page.waitForFunction(()=>{
    const c=document.querySelector('canvas'),stage=document.querySelector('.remote-canvas-stage')
    return matchMedia('(max-width:520px)').matches&&c&&stage&&c.getBoundingClientRect().width<=stage.clientWidth+1
  },undefined,{timeout:3000})
  await page.screenshot({path:resolve(output,'desktop-390.png'),animations:'disabled'})
  await page.setViewportSize({width:940,height:620})
  await close()
  await seen('desktop_stop')
  await page.getByRole('button',{name:'断开',exact:true}).click()
  await page.waitForFunction(()=>!document.querySelector('.connection-status strong')?.textContent?.includes('已连接'))
  assert.equal(await action('远程桌面').isDisabled(),true)
  await action('唤醒 WoL').click()
  await panel.getByLabel('MAC 地址').fill('02-00-00-00-00-01')
  await panel.getByRole('button',{name:'唤醒 WoL',exact:true}).click()
  await panel.getByText('唤醒包已发送',{exact:true}).waitFor()
  await close()

  await page.getByRole('button',{name:'本机共享',exact:true}).click()
  await page.getByRole('switch',{name:'启用中继'}).click()
  await page.getByLabel('中继服务器',{exact:true}).fill('relay.example.invalid:47780')
  await page.getByLabel('中继密码',{exact:true}).fill('TEST_ONLY_RELAY')
  await page.getByRole('button',{name:'启动共享'}).click()
  await page.getByText('中继已注册',{exact:true}).waitFor()
  await page.getByText('运行中',{exact:true}).waitFor()
  await page.screenshot({path:resolve(output,'share-relay.png'),animations:'disabled'})
  await page.getByRole('button',{name:'停止共享'}).click()
  await page.getByText('未启动',{exact:true}).waitFor()
  assert.deepEqual(errors,[])
  assert.deepEqual(external,[])
  await context.close()
  console.log('PASS: full-suite Vue UI with isolated session fixture, trust, all nine actions, desktop canvas/input gating, relay UI; no real remote effects.')
}finally{
  await browser?.close()
  await rm(home,{recursive:true,force:true})
}
