import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
export default defineConfig({ plugins: [vue()], base: './', build: { target: 'es2021', assetsInlineLimit: 100000, cssCodeSplit: false, rollupOptions: { output: { inlineDynamicImports: true } } } })