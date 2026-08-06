import { contextBridge } from 'electron'

/**
 * The bridge between the sandboxed renderer and the privileged main process.
 *
 * Deliberately almost empty. Every function exposed here is a hole in the isolation boundary,
 * so the rule is that nothing crosses unless the renderer genuinely cannot do it - and Firebase
 * and WebRTC both can. At present the renderer needs only to know which platform it is on.
 *
 * When something does need to cross (secure credential storage, printing a report), it is added
 * here as a single named function with a typed signature, never as a general "call anything"
 * escape hatch.
 */
const api = {
  platform: process.platform
} as const

export type PreloadApi = typeof api

contextBridge.exposeInMainWorld('desktop', api)
