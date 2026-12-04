<script setup lang="ts">
import { computed, ref, watchEffect } from 'vue'
import { AnimatePresence, motion, useMotionValue, useReducedMotion, useSpring, useTransform, type MotionValue } from 'motion-v'
import { Unplug, Plug, Play, Square } from 'lucide-vue-next'
import { t, vLocaleText } from '../i18n'

const props = defineProps<{
  active: boolean
  disabled: boolean
  mouseX: MotionValue<number>
  labelOverride?: string
  ariaLabelOverride?: string
  variant?: 'connection' | 'share'
}>()
defineEmits<{ toggle: [] }>()

const slot = ref<HTMLElement | null>(null)
const hovered = ref(false)
const focused = ref(false)
const keyboardFocus = useMotionValue(0)
const reduced = useMotionValue(0)
const reduceMotion = useReducedMotion()
const label = computed(() => props.labelOverride ?? t(props.active ? 'disconnect' : 'connect'))

watchEffect(() => reduced.set(reduceMotion.value ? 1 : 0))

// CDK FloatingDock's distance mapping and spring, anchored to a fixed slot so
// the growing button never moves the status text or its own proximity target.
const distance = useTransform<number, number>([props.mouseX, keyboardFocus, reduced], ([x, focus, reduce]) => {
  if (reduce) return 150
  if (focus) return 0
  const bounds = slot.value?.getBoundingClientRect()
  return bounds ? x - bounds.left - bounds.width / 2 : Infinity
})
const targetSize = useTransform(distance, [-150, 0, 150], [36, 56, 36])
const size = useSpring(targetSize, { mass: .1, stiffness: 150, damping: 12 })
const iconSize = useTransform(size, [36, 56], [18, 27])
const iconTransition = computed(() => ({ duration: reduceMotion.value ? 0 : .13 }))

function focusChanged(event: FocusEvent) {
  focused.value = (event.target as HTMLElement).matches(':focus-visible')
  keyboardFocus.set(focused.value ? 1 : 0)
}

function blur() {
  focused.value = false
  keyboardFocus.set(0)
}
</script>

<template>
  <div ref="slot" class="dock-toggle-slot">
    <motion.button class="dock-toggle" type="button" :disabled="disabled" :aria-label="ariaLabelOverride ?? t(active ? 'disconnectMock' : 'connectMock')"
      :style="{ width: reduceMotion ? 36 : size, height: reduceMotion ? 36 : size }"
      :while-press="disabled || reduceMotion ? undefined : { scale: .84 }"
      :transition="{ type: 'spring', stiffness: 400, damping: 18, mass: .5 }"
      @hover-start="hovered = true" @hover-end="hovered = false"
      @focus="focusChanged" @blur="blur" @click="$emit('toggle')">
      <motion.span class="dock-toggle-symbol" :style="{ width: reduceMotion ? 18 : iconSize, height: reduceMotion ? 18 : iconSize }" aria-hidden="true">
        <AnimatePresence mode="wait" :initial="false">
          <motion.span :key="active ? 'pause' : 'play'" class="dock-toggle-glyph"
            :initial="{ opacity: 0, scale: reduceMotion ? 1 : .6, rotate: reduceMotion ? 0 : -30 }"
            :animate="{ opacity: 1, scale: 1, rotate: 0 }"
            :exit="{ opacity: 0, scale: reduceMotion ? 1 : .6, rotate: reduceMotion ? 0 : 30 }"
            :transition="iconTransition">
            <template v-if="variant === 'share'">
              <Square v-if="active" :stroke-width="1.9" />
              <Play v-else :stroke-width="1.9" />
            </template>
            <template v-else>
              <Unplug v-if="active" :stroke-width="1.8" />
              <Plug v-else :stroke-width="1.8" />
            </template>
          </motion.span>
        </AnimatePresence>
      </motion.span>
    </motion.button>
    <Transition name="dock-tooltip">
      <span v-if="(hovered || focused) && !disabled" v-locale-text class="dock-toggle-tooltip" aria-hidden="true">{{ label }}</span>
    </Transition>
  </div>
</template>

<style scoped>
.dock-toggle-slot { position: relative; display: flex; align-items: center; justify-content: center; width: 56px; height: 40px; flex-shrink: 0; }
.dock-toggle { display: flex; align-items: center; justify-content: center; flex: none; padding: 0; border: 0; border-radius: 50%; background: var(--selection); color: var(--foreground); touch-action: manipulation; }
.dock-toggle:hover:not(:disabled) { background: color-mix(in oklab, var(--selection) 80%, var(--muted)); }
.dock-toggle:focus-visible { outline-offset: 4px; }
.dock-toggle-symbol { display: block; position: relative; pointer-events: none; }
.dock-toggle-glyph { position: absolute; inset: 0; display: flex; }
.dock-toggle-glyph svg { width: 100%; height: 100%; }
.dock-toggle-tooltip { position: absolute; top: calc(50% + 36px); padding: 4px 9px; border-radius: 6px; background: var(--selection); color: var(--foreground); font-size: 12px; line-height: 16px; white-space: nowrap; pointer-events: none; z-index: 1; }
.dock-tooltip-enter-active, .dock-tooltip-leave-active { transition: opacity 130ms ease, transform 180ms cubic-bezier(.2,.8,.2,1); }
.dock-tooltip-enter-from, .dock-tooltip-leave-to { opacity: 0; transform: translateY(-4px) scale(.94); }
</style>
