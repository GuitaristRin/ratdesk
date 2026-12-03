import { nextTick, ref, type Directive } from 'vue'
import zh from './locales/zh-CN.json'
import en from './locales/en.json'

export type Language = 'zh-CN' | 'en'
export type MessageKey = keyof typeof zh
const messages: Record<Language, typeof zh> = { 'zh-CN': zh, en }
export const locale = ref<Language>('zh-CN')
export const localeChanging = ref(false)
const displayedLocale = ref<Language>('zh-CN')
let initialized = false
let revision = 0
let changeTimer: ReturnType<typeof setTimeout> | undefined

export const vLocaleText: Directive<HTMLElement> = {
  beforeMount(element) {
    element.dataset.localeText = ''
  },
}

function applyLocale() {
  displayedLocale.value = locale.value
  document.documentElement.lang = locale.value
}

export function finishLocaleTransition() {
  revision++
  clearTimeout(changeTimer)
  changeTimer = undefined
  applyLocale()
  localeChanging.value = false
}

export function setLocale(language: Language) {
  if (initialized && locale.value === language) {
    if (document.hidden && localeChanging.value) finishLocaleTransition()
    return
  }
  const firstLoad = !initialized
  initialized = true
  locale.value = language
  const current = ++revision
  clearTimeout(changeTimer)
  if (firstLoad || displayedLocale.value === language || document.hidden
    || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    applyLocale()
    localeChanging.value = false
    return
  }

  // Keep saved/selected language current while the old copy fades away.
  // Repeated backend snapshots and superseded switches must not restart it.
  localeChanging.value = true
  void nextTick().then(() => {
    if (current !== revision) return
    changeTimer = setTimeout(async () => {
      if (current !== revision) return
      applyLocale()
      await nextTick()
      if (current === revision) localeChanging.value = false
    }, 140)
  })
}

export function t(key: MessageKey): string {
  return messages[displayedLocale.value][key]
}
