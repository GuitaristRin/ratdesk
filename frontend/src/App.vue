<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { Check, Monitor, Plus, Settings, Share2, X } from 'lucide-vue-next'
import DevicePage from './components/DevicePage.vue'
import SharePage from './components/SharePage.vue'
import SettingsPage from './components/SettingsPage.vue'
import { finishLocaleTransition, locale, localeChanging, setLocale, t, vLocaleText } from './i18n'
import { useDeviceBook } from './useDeviceBook'
const pages = [
  { id: 'devices', title: 'navDevices', icon: Monitor },
  { id: 'share', title: 'navShare', icon: Share2 },
  { id: 'settings', title: 'navSettings', icon: Settings },
] as const
type Page = typeof pages[number]['id']
const page = ref<Page>('devices')
const pageIndex = computed(() => pages.findIndex(item => item.id === page.value))
const book = useDeviceBook()
const { desktop, notice, error, mutatingLocked } = book
const devicePage = ref<InstanceType<typeof DevicePage> | null>(null)
function setPage(value: Page) { page.value = value; error.value = null }
function visibilityChanged() { if (document.hidden) finishLocaleTransition() }
onMounted(() => {
  // Only the local UI preference is persisted; never write host credentials to WebView storage.
  let language: 'zh-CN' | 'en' = 'zh-CN'
  if (desktop) { try { if (localStorage.getItem('ratdesk.language') === 'en') language = 'en' } catch { /* local storage disabled */ } }
  setLocale(language)
  document.addEventListener('visibilitychange', visibilityChanged)
})
watch(locale, value => { if (desktop) { try { localStorage.setItem('ratdesk.language', value) } catch { /* cosmetic setting only */ } } })
onUnmounted(() => {
  document.removeEventListener('visibilitychange', visibilityChanged)
  finishLocaleTransition()
})
</script>
<template>
  <div class="app-shell" :class="{ 'locale-changing': localeChanging }">
    <aside class="sidebar">
      <nav class="navigation" :aria-label="t('navigationLabel')">
        <span class="nav-highlight" :style="{ transform: 'translateY(' + pageIndex * 46 + 'px)' }" aria-hidden="true"></span>
        <button v-for="item in pages" :key="item.id" class="nav-item" :class="{ selected: page === item.id }"
          :aria-label="t(item.title)" :aria-current="page === item.id ? 'page' : undefined" :title="t(item.title)" @click="setPage(item.id)">
          <component :is="item.icon" :size="17" :stroke-width="1.6" /><span v-locale-text>{{ t(item.title) }}</span>
        </button>
      </nav>
    </aside>
    <main class="workspace">
      <header class="page-header">
        <h1 v-locale-text>{{ t(pages[pageIndex].title) }}</h1>
        <Transition name="saved">
          <span v-if="notice" class="saved-label" role="status"><Check :size="13" /><span v-locale-text>{{ t(notice) }}</span></span>
        </Transition>
        <button v-if="page === 'devices'" class="button primary add-button" :disabled="mutatingLocked || !devicePage" @click="devicePage?.openEditor()"><Plus :size="15" :stroke-width="1.8" /><span v-locale-text>{{ t('add') }}</span></button>
      </header>
      <div class="page-container">
        <Transition name="page" mode="out-in" appear>
          <DevicePage v-if="page === 'devices'" ref="devicePage" key="devices" :book="book" />
          <SharePage v-else-if="page === 'share'" key="share" :book="book" />
          <SettingsPage v-else key="settings" :book="book" />
        </Transition>
      </div>
      <Transition name="toast"><div v-if="error" class="error-toast" role="alert"><span>{{ t(error) }}</span><button class="icon-button" :aria-label="t('close')" @click="error = null"><X :size="14" /></button></div></Transition>
    </main>
  </div>
</template>
