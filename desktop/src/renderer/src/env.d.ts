/// <reference types="vite/client" />

import type { PreloadApi } from '../../preload'

// This file has an import, which makes it a module — so every ambient declaration in it has to
// sit inside `declare global` to reach global scope. Left outside, the ImportMetaEnv
// augmentation below would silently apply to nothing.
declare global {
  interface Window {
    /** Exposed by the preload bridge. Deliberately minimal — see src/preload/index.ts. */
    readonly desktop: PreloadApi
  }

  interface ImportMetaEnv {
    readonly VITE_FIREBASE_API_KEY: string
    readonly VITE_FIREBASE_AUTH_DOMAIN: string
    readonly VITE_FIREBASE_PROJECT_ID: string
    readonly VITE_FIREBASE_STORAGE_BUCKET: string
    readonly VITE_FIREBASE_MESSAGING_SENDER_ID: string
    readonly VITE_FIREBASE_APP_ID: string
    readonly VITE_FIREBASE_DATABASE_URL: string
  }

  interface ImportMeta {
    readonly env: ImportMetaEnv
  }
}
