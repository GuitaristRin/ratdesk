<script setup lang="ts">
import { locale, setLocale, t, vLocaleText, type Language } from '../i18n'
import { version } from '../../package.json'
import { ExternalLink } from 'lucide-vue-next'
import type { DeviceBook } from '../useDeviceBook'
const props = defineProps<{ book: DeviceBook }>()
const repo = 'https://github.com/flyingsprialrat/ratdesk'
async function openRepo(event: MouseEvent) {
  const bridge = window.__RATDESK_LOCAL_BRIDGE__
  if (!bridge?.openRepository) return
  event.preventDefault()
  try {
    await bridge.openRepository()
  } catch { props.book.error.value = 'linkError' }
}
const languages = [{ value: 'zh-CN', label: '简体中文' }, { value: 'en', label: 'English' }] as const
function changeLanguage(value: Language) { setLocale(value) }
</script>
<template>
  <section class="page">
    <div class="setting-group first-group"><h2 v-locale-text>{{ t('general') }}</h2><div class="settings-list">
      <div class="setting-row"><span class="setting-label" v-locale-text>{{ t('language') }}</span>
        <div class="language-control" role="radiogroup" :aria-label="t('language')">
          <span class="language-highlight" :style="{ transform: locale === 'en' ? 'translateX(100%)' : 'translateX(0)' }" aria-hidden="true"></span>
          <label v-for="language in languages" :key="language.value" class="language-option" :class="{ selected: locale === language.value }"><input type="radio" name="language" :value="language.value" :checked="locale === language.value" @change="changeLanguage(language.value)" /><span>{{ language.label }}</span></label>
        </div>
      </div>
    </div></div>
    <div class="setting-group"><h2 v-locale-text>{{ t('about') }}</h2><dl class="settings-list about-list">
      <div class="setting-row"><dt v-locale-text>{{ t('version') }}</dt><dd>{{ version }}</dd></div>
      <div class="setting-row"><dt v-locale-text>{{ t('repository') }}</dt><dd><a class="author-link repo-link" :href="repo" target="_blank" rel="noopener noreferrer" @click="openRepo">flyingsprialrat/ratdesk <ExternalLink :size="13" :stroke-width="1.7" /></a></dd></div>
    </dl></div>
  </section>
</template>
