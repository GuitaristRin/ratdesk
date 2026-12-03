<script setup lang="ts">
import { computed, ref, nextTick } from 'vue'
import { X, Folder, File, ArrowUp, RefreshCw, Download, Upload, FolderPlus, Trash2 } from 'lucide-vue-next'
import { t } from '../i18n'
import type { DeviceBook } from '../useDeviceBook'
import type { RemoteReply, RemoteRequest } from '../types'
import { remoteMessage } from '../remoteErrors'
import RemoteDesktop from './RemoteDesktop.vue'
export type ToolName = 'desktop' | 'files' | 'terminal' | 'speed' | 'clipget' | 'clipset' | 'screen' | 'info' | 'wake'
type Entry={n:string;d:boolean;s:number;m:number}
const props=defineProps<{ book:DeviceBook }>()
const dialog=ref<HTMLDialogElement|null>(null)
const desktopView=ref<InstanceType<typeof RemoteDesktop>|null>(null)
const active=ref<ToolName|null>(null)
const busy=ref(false)
const transferActive=ref(false)
const progress=ref<{index:number;count:number;done:number;total:number;speed:number}|null>(null)
let progressTimer:ReturnType<typeof setTimeout>|undefined
async function refreshProgress(){
  if(!transferActive.value)return
  const r=await props.book.remoteRequest({op:'progress'})
  if(transferActive.value&&r.ok)progress.value=r.progress as typeof progress.value
  if(transferActive.value)progressTimer=setTimeout(refreshProgress,300)
}
async function cancelTransfer(){
  if(transferActive.value&&window.confirm(t('confirmCancelTransfer')))await props.book.remoteRequest({op:'cancel'})
}
const error=ref('')
const notice=ref('')
const path=ref('')
const entries=ref<Entry[]>([])
const selected=ref<string[]>([])
const newFolder=ref('')
const command=ref('')
const terminalOutput=ref('')
const terminalView=ref<HTMLElement|null>(null)
const screenshot=ref('')
const info=ref<Record<string,unknown>>({})
const speedMb=ref(32)
const speedResult=ref<{down:number;up:number}|null>(null)
const mac=ref('')
const title=computed(()=>active.value?t(active.value):'')
let generation=0
function reset(){error.value='';notice.value='';path.value='';entries.value=[];selected.value=[];newFolder.value='';command.value='';terminalOutput.value='';screenshot.value='';info.value={};speedResult.value=null;mac.value=''}
async function run(request:RemoteRequest, success?:()=>void):Promise<RemoteReply> {
  if(busy.value)return {ok:false,error:'busy'}
  const current=generation
  busy.value=true;error.value='';notice.value=''
  const transfer=['upload','upload_folder','upload_drop','download','speed'].includes(request.op)
  if(transfer){transferActive.value=true;progress.value=null;progressTimer=setTimeout(refreshProgress,300)}
  try {
    const reply=await props.book.remoteRequest(request)
    if(current!==generation)return reply
    if(!reply.ok) { if(reply.error!=='cancelled')error.value=remoteMessage(reply) }
    else success?.()
    return reply
  } finally {if(transfer){transferActive.value=false;clearTimeout(progressTimer)}if(current===generation)busy.value=false}
}
function close(){if(busy.value||desktopView.value?.uploading)return;generation++;active.value=null;reset();dialog.value?.close()}
async function open(tool:ToolName){
  if(busy.value)return
  generation++;reset();active.value=tool;await nextTick();dialog.value?.showModal()
  if(tool==='files')await list()
  else if(tool==='info'){const r=await run({op:'info'});if(r.ok)info.value=(r.info||{}) as Record<string,unknown>}
  else if(tool==='screen')await capture()
  else if(tool==='clipget'||tool==='clipset')await run({op:tool==='clipget'?'clip_get':'clip_set'},()=>notice.value=t(tool==='clipget'?'clipboardReceived':'clipboardSent'))
}
async function list(target?:string){const r=await run({op:'files',path:target||''});if(r.ok){path.value=String(r.cwd||'');entries.value=(r.entries||[]) as Entry[];selected.value=[]}}
function select(name:string){selected.value=selected.value.includes(name)?selected.value.filter(x=>x!==name):[...selected.value,name]}
function size(n:number){if(n<1024)return n+' B';if(n<1048576)return (n/1024).toFixed(1)+' KB';if(n<1073741824)return (n/1048576).toFixed(1)+' MB';return (n/1073741824).toFixed(1)+' GB'}
async function mkdir(){const name=newFolder.value.trim();if(!name)return;const r=await run({op:'mkdir',path:name});if(r.ok){newFolder.value='';await list()}}
async function remove(){if(!selected.value.length||!window.confirm(t('confirmRemoteDelete')))return;const r=await run({op:'delete',paths:[...selected.value]});if(r.ok)await list()}
async function upload(folder:boolean){if(!window.confirm(t('confirmUpload')))return;const r=await run({op:folder?'upload_folder':'upload'});if(r.ok){await list();notice.value=t('transferDone')}}
async function dropFiles(event:DragEvent){
  const files=Array.from(event.dataTransfer?.files||[])
  if(busy.value||!files.length)return
  const r=await run({op:'upload_drop',files})
  if(r.ok){await list();notice.value=t('transferDone')}
}
async function download(){const r=await run({op:'download',paths:[...selected.value]});if(r.ok)notice.value=t('transferDone')}
async function terminal(){
  const cmd=command.value.trim();if(!cmd)return
  command.value='';terminalOutput.value+=(terminalOutput.value?'\n':'')+'> '+cmd+'\n'
  const r=await run({op:'terminal',command:cmd})
  if(r.ok)terminalOutput.value+=String(r.out||'')+String(r.err||'')+'\n['+t('exitCode')+' '+r.code+' · '+r.elapsed+' s]\n'
  else terminalOutput.value+=remoteMessage(r)+'\n'
  if(terminalOutput.value.length>250000)terminalOutput.value=terminalOutput.value.slice(-250000)
  await nextTick();if(terminalView.value)terminalView.value.scrollTop=terminalView.value.scrollHeight
}
async function capture(){const r=await run({op:'screen'});if(r.ok && typeof r.png==='string')screenshot.value='data:image/png;base64,'+r.png}
async function speed(){const r=await run({op:'speed',mb:speedMb.value});if(r.ok)speedResult.value={down:Number(r.down),up:Number(r.up)}}
async function wake(){const r=await run({op:'wake',mac:mac.value.trim()});if(r.ok)notice.value=t('wakeSent')}
defineExpose({open})
</script>
<template>
  <dialog ref="dialog" class="remote-dialog" :class="{'desktop-dialog':active==='desktop'}" @cancel.prevent="close">
    <div v-if="active" class="remote-panel">
      <header class="remote-panel-header"><div><h1>{{ title }}</h1><small>{{ book.active.value?.name || book.selected.value?.name }}</small></div><button class="icon-button" :disabled="busy||desktopView?.uploading" :aria-label="t('close')" @click="close"><X :size="20"/></button></header>
      <RemoteDesktop v-if="active==='desktop'" ref="desktopView" :book="book" />
      <template v-else-if="active==='files'">
        <form class="remote-toolbar" @submit.prevent="list(path)"><button type="button" class="icon-button" :disabled="busy" :aria-label="t('parentFolder')" @click="list('..')"><ArrowUp :size="17"/></button><input v-model="path" :disabled="busy" :aria-label="t('remotePath')" /><button class="button secondary" :disabled="busy">{{ t('go') }}</button><button class="icon-button" type="button" :disabled="busy" :aria-label="t('refresh')" @click="list()"><RefreshCw :size="15"/></button></form>
        <div class="remote-toolbar file-actions"><button class="button secondary" :disabled="busy||!selected.length" @click="download"><Download :size="15"/>{{ t('download') }}</button><button class="button secondary" :disabled="busy" @click="upload(false)"><Upload :size="15"/>{{ t('uploadFiles') }}</button><button class="button secondary" :disabled="busy" @click="upload(true)"><Folder :size="15"/>{{ t('uploadFolder') }}</button><button class="button secondary danger-text" :disabled="busy||!selected.length" @click="remove"><Trash2 :size="15"/>{{ t('remove') }}</button></div>
        <div class="remote-files" @dragover.prevent @drop.prevent="dropFiles"><button v-for="entry in entries" :key="entry.n" class="remote-file-row" :class="{selected:selected.includes(entry.n)}" :disabled="busy" :aria-pressed="selected.includes(entry.n)" @click="select(entry.n)" @dblclick="entry.d && list(entry.n)"><component :is="entry.d?Folder:File" :size="17"/><span :title="entry.n">{{ entry.n }}</span><small>{{ entry.d?'—':size(entry.s) }}</small><small>{{ new Date(entry.m*1000).toLocaleDateString() }}</small></button><span v-if="!entries.length&&!busy" class="remote-empty">{{ t('emptyFolder') }}</span></div>
        <form class="remote-toolbar" @submit.prevent="mkdir"><input v-model="newFolder" :placeholder="t('newFolder')" :disabled="busy"/><button class="button secondary" :disabled="busy||!newFolder.trim()"><FolderPlus :size="15"/>{{ t('createFolder') }}</button></form>
      </template>
      <template v-else-if="active==='terminal'"><pre ref="terminalView" class="terminal-output">{{ terminalOutput || t('terminalReady') }}</pre><form class="remote-toolbar" @submit.prevent="terminal"><input v-model="command" :disabled="busy" :aria-label="t('command')" maxlength="16000" spellcheck="false" autocomplete="off" class="terminal-command"/><button class="button primary" :disabled="busy||!command.trim()">{{ t('execute') }}</button></form></template>
      <template v-else-if="active==='speed'"><div class="remote-toolbar"><select v-model.number="speedMb" :disabled="busy"><option v-for="mb in [8,32,128,512]" :key="mb" :value="mb">{{ mb }} MB</option></select><button class="button primary" :disabled="busy" @click="speed">{{ t('beginTest') }}</button></div><div v-if="speedResult" class="speed-result"><div><small>{{ t('downloadSpeed') }}</small><strong>{{ speedResult.down.toFixed(1) }} MB/s</strong></div><div><small>{{ t('uploadSpeed') }}</small><strong>{{ speedResult.up.toFixed(1) }} MB/s</strong></div></div></template>
      <template v-else-if="active==='info'"><dl class="remote-info"><div v-for="(value,key) in info" v-show="key!=='ok' && key!=='caps'" :key="key"><dt>{{ key }}</dt><dd>{{ typeof value === 'number' && String(key).match(/^(mem|disk)_/) ? size(value) : value }}</dd></div></dl></template>
      <template v-else-if="active==='screen'"><div class="screenshot-view"><img v-if="screenshot" :src="screenshot" :alt="t('screen')"/><span v-else>{{ t('waitingFrame') }}</span></div><div class="remote-toolbar"><button class="button secondary" :disabled="busy" @click="capture">{{ t('refresh') }}</button><button class="button primary" :disabled="busy||!screenshot" @click="run({op:'save_screen'},()=>notice=t('savedFile'))">{{ t('save') }}</button></div></template>
      <template v-else-if="active==='wake'"><form class="remote-toolbar" @submit.prevent="wake"><input v-model="mac" placeholder="AA-BB-CC-DD-EE-FF" :aria-label="t('macAddress')" maxlength="32" :disabled="busy"/><button class="button primary" :disabled="busy||!mac.trim()">{{ t('wake') }}</button></form></template>
      <div v-if="busy" class="transfer-status" role="status">
        <template v-if="transferActive && progress">
          <progress :value="progress.done" :max="Math.max(1,progress.total)" />
          <span>{{ progress.index }}/{{ progress.count }} · {{ size(progress.done) }} / {{ size(progress.total) }} · {{ (progress.speed/1e6).toFixed(1) }} MB/s</span>
        </template><span v-else>{{ t('pleaseWait') }}</span>
        <button v-if="transferActive" class="button secondary" @click="cancelTransfer">{{ t('cancelTransfer') }}</button>
      </div>
      <p v-if="notice" class="remote-notice" role="status">{{ notice }}</p>
      <p v-if="error" class="remote-error" role="alert">{{ error }}</p>
    </div>
  </dialog>
</template>
