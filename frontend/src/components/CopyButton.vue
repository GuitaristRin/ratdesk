<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { Check, Copy } from 'lucide-vue-next'
import { t, vLocaleText } from '../i18n'

const props = withDefaults(defineProps<{ value: string; label: string; iconSize?: number }>(), { iconSize: 15 })
const emit = defineEmits<{ failure: [] }>()
const copied = ref(false)
let timer: ReturnType<typeof setTimeout> | undefined
let revision = 0
function reset() {
  revision++
  clearTimeout(timer)
  copied.value = false
}
watch(() => props.value, reset)
onBeforeUnmount(reset)
async function copy() {
  const current = ++revision
  try {
    await navigator.clipboard.writeText(props.value)
    if (current !== revision) return
    copied.value = true
    clearTimeout(timer)
    timer = setTimeout(() => { copied.value = false }, 1600)
  } catch {
    if (current !== revision) return
    reset()
    emit('failure')
  }
}
</script>

<template>
  <button type="button" class="icon-button copy-button" :data-copied="copied" :aria-label="label"
    :title="copied ? t('copied') : label" @click="copy">
    <span class="animated-action-icon" :style="{ width: iconSize + 'px', height: iconSize + 'px' }" aria-hidden="true">
      <Transition name="action-icon">
        <Check v-if="copied" key="check" :size="iconSize" :stroke-width="1.9" />
        <Copy v-else key="copy" :size="iconSize" :stroke-width="1.7" />
      </Transition>
    </span>
    <Transition name="copy-feedback">
      <span v-if="copied" class="copy-feedback-label" v-locale-text aria-hidden="true">{{ t('copied') }}</span>
    </Transition>
    <span class="copy-feedback-status" role="status" aria-live="polite">{{ copied ? t('copied') : '' }}</span>
  </button>
</template>
