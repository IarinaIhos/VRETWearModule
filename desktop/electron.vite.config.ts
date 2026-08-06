import { resolve } from 'path'
import { defineConfig, externalizeDepsPlugin } from 'electron-vite'
import react from '@vitejs/plugin-react'

/**
 * Three separate builds, because the three processes have genuinely different capabilities:
 * the main process runs in Node, the preload runs in an isolated bridge context, and the
 * renderer runs sandboxed with browser APIs only.
 */
export default defineConfig({
  main: {
    plugins: [externalizeDepsPlugin()]
  },
  preload: {
    plugins: [externalizeDepsPlugin()]
  },
  renderer: {
    resolve: {
      alias: {
        '@domain': resolve('src/renderer/src/domain'),
        '@application': resolve('src/renderer/src/application'),
        '@infrastructure': resolve('src/renderer/src/infrastructure'),
        '@presentation': resolve('src/renderer/src/presentation')
      }
    },
    plugins: [react()]
  }
})
