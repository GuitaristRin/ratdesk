<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { Clipboard, ClipboardPaste, Maximize, RefreshCw, Lock, Unlock } from 'lucide-vue-next'
import type { DeviceBook } from '../useDeviceBook'
import { t } from '../i18n'
import { remoteMessage } from '../remoteErrors'
import type { RemoteReply, RemoteRequest } from '../types'
const props = defineProps<{ book: DeviceBook }>()
const canvas = ref<HTMLCanvasElement | null>(null)
const stage = ref<HTMLElement | null>(null)
const fit = ref({width:0,height:0})
let observer: ResizeObserver | undefined
const view = ref<HTMLElement | null>(null)
const quality = ref('auto')
const monitors = ref<{ w: number; h: number; primary?: boolean }[]>([])
const monitor = ref(0)
const ready = ref(false)
const uploading = ref(false)
defineExpose({uploading})
const failure = ref('')
const uploadNotice = ref('')
const paused = ref(false)
const viewOnly = ref(true)
const clipSync = ref(false)
const rtt = ref<number|null>(null)
const resolution = ref('')
const cursorShape = ref('default')
const cursorStyle = computed(() => viewOnly.value ? 'default' : cursorShape.value)
function resizeCanvas() {
  const area=stage.value,c=canvas.value
  if(!area||!c||!resolution.value)return
  const ratio=Math.min(area.clientWidth/c.width,area.clientHeight/c.height)
  fit.value={width:Math.floor(c.width*ratio),height:Math.floor(c.height*ratio)}
}
const cursorMap: Record<string,string> = { arrow:'default', ibeam:'text', hand:'pointer', wait:'wait', cross:'crosshair', sizewe:'ew-resize', sizens:'ns-resize', sizenwse:'nwse-resize', sizenesw:'nesw-resize', sizeall:'move', no:'not-allowed' }
let closed = false
let frameTimer: ReturnType<typeof setTimeout> | undefined
let inputHandle = 0
let sending = false
let queued: Record<string,unknown>[] = []
type Patch = {width:number;height:number;x:number;y:number;w:number;h:number;pixels:string}
async function run(request: RemoteRequest): Promise<RemoteReply> {
  const response = await props.book.remoteRequest(request)
  if (!response.ok && !closed) failure.value = remoteMessage(response)
  return response
}
async function draw(frame: Patch) {
  const c = canvas.value
  if (!c || closed) return
  const {width,height,x,y,w,h,pixels} = frame
  if (![width,height,x,y,w,h].every(Number.isInteger) || width < 1 || height < 1 || width*height > 16777216 || x<0 || y<0 || w<1 || h<1 || x+w>width || y+h>height) throw Error('frame')
  const binary = atob(pixels)
  const bytes = new Uint8Array(binary.length)
  for(let i=0;i<binary.length;i++) bytes[i]=binary.charCodeAt(i)
  const decoded = new Uint8Array(await new Response(new Blob([bytes]).stream().pipeThrough(new DecompressionStream('deflate'))).arrayBuffer())
  if (decoded.length !== w*h*4 || closed || !canvas.value) throw Error('frame')
  const rgba = new Uint8ClampedArray(decoded.length)
  for (let i=0; i<decoded.length; i+=4) { rgba[i]=decoded[i+2]; rgba[i+1]=decoded[i+1]; rgba[i+2]=decoded[i]; rgba[i+3]=255 }
  if (c.width!==width || c.height!==height) { c.width=width; c.height=height }
  c.getContext('2d')?.putImageData(new ImageData(rgba,w,h),x,y)
  resolution.value = width + ' × ' + height
  resizeCanvas()
}
async function poll() {
  if (closed || uploading.value) return
  const response = await run({op:'desktop_frame'})
  if (closed || !response.ok) return
  try {
    if (response.frame) await draw(response.frame as Patch)
    paused.value = !!response.paused
    rtt.value = typeof response.rtt === 'number' ? response.rtt : null
    cursorShape.value = cursorMap[String(response.cursor)] || 'default'
    if (clipSync.value && typeof response.clip === 'string') {
      try { await navigator.clipboard.writeText(response.clip) } catch { failure.value = t('localError') }
    }
  } catch { if (!closed) failure.value=t('frameTooLarge') }
  if (!closed && !uploading.value) frameTimer=setTimeout(poll, 45)
}
onMounted(async () => {
  if(stage.value){observer=new ResizeObserver(resizeCanvas);observer.observe(stage.value)}
  const response = await run({op:'desktop_start',quality:quality.value})
  if (!response.ok) return
  if (closed) { await props.book.remoteRequest({op:'desktop_stop'}); return }
  monitors.value = (response.monitors || []) as typeof monitors.value
  ready.value=true
  void poll()
})
function send(event: Record<string,unknown>) {
  if (closed || uploading.value || viewOnly.value || !ready.value) return
  if (event.op==='mm' && queued[queued.length-1]?.op==='mm') queued[queued.length-1]=event
  else if (queued.length < 128) queued.push(event)
  else queued=[{op:"release"}] // Never leave a pressed key held if the renderer is overloaded.
  if (!inputHandle) inputHandle=requestAnimationFrame(flush)
}
async function flush() {
  inputHandle=0
  if (closed || sending || !queued.length) return
  sending=true
  const events=queued; queued=[]
  await run({op:'desktop_input',events})
  sending=false
  if (queued.length && !closed && !inputHandle) inputHandle=requestAnimationFrame(flush)
}
function release() {
  queued=[]
  if (ready.value && !closed) void props.book.remoteRequest({op:'desktop_control',action:'release'})
}
function point(ev: PointerEvent) {
  const c=canvas.value;if(!c || !resolution.value) return null
  const r=c.getBoundingClientRect()
  if(r.width<1 || r.height<1) return null
  const x=Math.max(0,Math.min(c.width-1,Math.floor((ev.clientX-r.left)*c.width/r.width)))
  const y=Math.max(0,Math.min(c.height-1,Math.floor((ev.clientY-r.top)*c.height/r.height)))
  return {op:'mm',x,y}
}
function move(ev:PointerEvent) { const p=point(ev);if(p) send(p) }
function mouse(ev:PointerEvent,down:boolean) {
  if(viewOnly.value) return
  ev.preventDefault()
  if(down) { canvas.value?.focus(); try { canvas.value?.setPointerCapture(ev.pointerId) } catch {} }
  const p=point(ev);if(p) send(p)
  const btn=([1,3,2,4,5])[ev.button];if(btn) send({op:down?'md':'mu',btn})
}
function wheel(ev:WheelEvent) { if(viewOnly.value)return;ev.preventDefault();const delta=ev.deltaY||ev.deltaX;if(delta)send({op:ev.deltaY?'wh':'whh',d:delta>0?-1:1}) }
const keys:Record<string,number> = { Backspace:8,Tab:9,Enter:13,NumpadEnter:13,ShiftLeft:160,ShiftRight:161,ControlLeft:162,ControlRight:163,AltLeft:164,AltRight:165,Pause:19,CapsLock:20,Escape:27,Space:32,PageUp:33,PageDown:34,End:35,Home:36,ArrowLeft:37,ArrowUp:38,ArrowRight:39,ArrowDown:40,PrintScreen:44,Insert:45,Delete:46,MetaLeft:91,MetaRight:92,ContextMenu:93,NumLock:144,ScrollLock:145,Semicolon:186,Equal:187,Comma:188,Minus:189,Period:190,Slash:191,Backquote:192,BracketLeft:219,Backslash:220,BracketRight:221,Quote:222,NumpadMultiply:106,NumpadAdd:107,NumpadSubtract:109,NumpadDecimal:110,NumpadDivide:111 }
function vk(code:string) {
  if(/^Key[A-Z]$/.test(code)) return code.charCodeAt(3)
  if(/^Digit[0-9]$/.test(code)) return code.charCodeAt(5)
  if(/^Numpad[0-9]$/.test(code)) return 96+Number(code.slice(6))
  if(/^F([1-9]|1[0-9]|2[0-4])$/.test(code)) return 111+Number(code.slice(1))
  return keys[code]
}
function key(ev:KeyboardEvent,down:boolean) { if(viewOnly.value)return;const value=vk(ev.code);if(value){ev.preventDefault();send({op:down?'kd':'ku',vk:value})} }
async function control(action:string, values: Record<string,unknown>={}) { return run({op:'desktop_control',action,...values}) }
async function toggleView() {
  const next=!viewOnly.value
  if(next) release()
  if((await control('view',{viewOnly:next})).ok)viewOnly.value=next
}
async function toggleClip() {
  const next=!clipSync.value
  if((await control('clip_sync',{enabled:next})).ok)clipSync.value=next
}
async function dropFiles(event:DragEvent) {
  const files=Array.from(event.dataTransfer?.files||[])
  if(!ready.value||uploading.value||!files.length)return
  release();uploading.value=true;uploadNotice.value='';clearTimeout(frameTimer)
  try { const r=await run({op:'upload_drop',files}); if(r.ok) uploadNotice.value=t('transferDone') }
  finally { uploading.value=false;if(!closed)void poll() }
}
async function cancelTransfer(){
  if(uploading.value&&window.confirm(t('confirmCancelTransfer')))await props.book.remoteRequest({op:'cancel'})
}
async function fullscreen() {
  if(document.fullscreenElement) await document.exitFullscreen()
  else { try { await view.value?.requestFullscreen() } catch { failure.value=t('localError') } }
}
onBeforeUnmount(() => {
  release();closed=true;observer?.disconnect();clearTimeout(frameTimer);cancelAnimationFrame(inputHandle);queued=[]
  if(ready.value) void props.book.remoteRequest({op:'desktop_stop'})
  if(document.fullscreenElement) void document.exitFullscreen()
})
</script>
<template>
  <div ref="view" class="remote-desktop-view">
    <div class="remote-toolbar">
      <button class="button secondary" :disabled="!ready" @click="toggleView"><component :is="viewOnly ? Lock : Unlock" :size="14"/>{{ t(viewOnly ? 'viewOnly' : 'controlEnabled') }}</button>
      <select v-model="quality" :disabled="!ready" :aria-label="t('quality')" @change="control('quality',{quality})">
        <option value="auto">{{ t('qualityAuto') }}</option><option value="fluent">{{ t('qualityFluent') }}</option><option value="hd">{{ t('qualityHd') }}</option><option value="eco">{{ t('qualityEco') }}</option>
      </select>
      <select v-if="monitors.length>1" v-model.number="monitor" :aria-label="t('monitor')" @change="control('monitor',{index:monitor})"><option v-for="(m,i) in monitors" :key="i" :value="i">{{ i+1 }} · {{ m.w }}×{{ m.h }}</option></select>
      <button class="icon-button" :disabled="!ready" :title="t('resync')" :aria-label="t('resync')" @click="control('resync')"><RefreshCw :size="15"/></button>
      <button class="icon-button" :disabled="!ready" :title="t('clipget')" :aria-label="t('clipget')" @click="run({op:'clip_get'})"><Clipboard :size="15"/></button>
      <button class="icon-button" :disabled="!ready" :title="t('clipset')" :aria-label="t('clipset')" @click="run({op:'clip_set'})"><ClipboardPaste :size="15"/></button>
      <button class="button secondary" :disabled="!ready" :aria-pressed="clipSync" @click="toggleClip">{{ t('clipSync') }}</button>
      <button class="icon-button" :title="t('fullscreen')" :aria-label="t('fullscreen')" @click="fullscreen"><Maximize :size="15"/></button>
      <button v-if="uploading" class="button secondary" @click="cancelTransfer">{{ t('cancelTransfer') }}</button>
      <span class="remote-rtt">{{ resolution }} <template v-if="rtt !== null">· {{ Math.round(rtt) }} ms</template></span>
    </div>
    <div ref="stage" class="remote-canvas-stage" @dragover.prevent @drop.prevent="dropFiles">
      <canvas ref="canvas" class="remote-canvas" tabindex="0" :style="{cursor:cursorStyle,width:fit.width ? fit.width+'px' : 'auto',height:fit.height ? fit.height+'px' : 'auto'}" v-show="resolution" @pointermove="move" @pointerdown="mouse($event,true)" @pointerup="mouse($event,false)" @pointercancel="release" @blur="release" @wheel="wheel" @keydown="key($event,true)" @keyup="key($event,false)" @contextmenu.prevent />
      <span v-if="!resolution || paused" class="canvas-status">{{ t(paused ? 'desktopPaused' : 'waitingFrame') }}</span>
    </div>
    <p v-if="uploadNotice" class="remote-notice" role="status">{{ uploadNotice }}</p>
    <p v-if="failure" class="remote-error" role="alert">{{ failure }}</p>
  </div>
</template>
