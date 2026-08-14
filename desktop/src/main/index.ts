import { app, shell, BrowserWindow, session } from 'electron'
import { join } from 'path'

const isDev = process.env['ELECTRON_RENDERER_URL'] !== undefined

/**
 * Firebase's endpoints, and nothing else.
 *
 * Applied as a response header rather than a meta tag so it can differ between development and
 * the packaged app. The production policy admits no remote scripts at all; in development Vite
 * serves the renderer and needs its own inline scripts and an HMR socket, so refusing them
 * would simply mean the app does not run.
 */
function contentSecurityPolicy(): string {
  const firebase = [
    'https://*.googleapis.com',
    'https://*.firebaseio.com',
    'wss://*.firebaseio.com',
    'https://*.firebasedatabase.app',
    'wss://*.firebasedatabase.app',
    'https://securetoken.googleapis.com',
    'https://identitytoolkit.googleapis.com'
  ].join(' ')

  const script = isDev ? "'self' 'unsafe-inline' 'unsafe-eval'" : "'self'"
  const connect = isDev ? `'self' ws://localhost:* http://localhost:* ${firebase}` : `'self' ${firebase}`

  return [
    "default-src 'self'",
    `script-src ${script}`,
    "style-src 'self' 'unsafe-inline'",
    "img-src 'self' data: blob:",
    "font-src 'self' data:",
    `connect-src ${connect}`,
    "frame-src 'none'",
    "object-src 'none'",
    "base-uri 'none'"
  ].join('; ')
}

/**
 * The main process owns the window and nothing else.
 *
 * No clinical logic lives here. Firebase's real-time listeners and, later, WebRTC are browser
 * APIs that belong in the renderer - moving them here would mean reimplementing both over IPC
 * for no gain, and would widen the privileged surface for no reason.
 */

function createWindow(): void {
  const window = new BrowserWindow({
    width: 1440,
    height: 900,
    minWidth: 1024,
    minHeight: 700,
    show: false,
    autoHideMenuBar: true,
    backgroundColor: '#101418',
    webPreferences: {
      preload: join(__dirname, '../preload/index.cjs'),

      // Electron's reputation for insecurity comes from applications that leave these at the
      // permissive end. A therapist workstation handling Article 9 health data should not.
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true
    }
  })

  // Shown only once painted, so the window never appears as a white flash.
  window.on('ready-to-show', () => window.show())

  // Any link that would navigate away opens in the real browser instead. Nothing outside this
  // application should ever render inside its window.
  window.webContents.setWindowOpenHandler(({ url }) => {
    void shell.openExternal(url)
    return { action: 'deny' }
  })

  if (process.env['ELECTRON_RENDERER_URL']) {
    void window.loadURL(process.env['ELECTRON_RENDERER_URL'])
  } else {
    void window.loadFile(join(__dirname, '../renderer/index.html'))
  }
}

void app.whenReady().then(() => {
  session.defaultSession.webRequest.onHeadersReceived((details, callback) => {
    callback({
      responseHeaders: {
        ...details.responseHeaders,
        'Content-Security-Policy': [contentSecurityPolicy()]
      }
    })
  })

  createWindow()

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow()
  })
})

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit()
})
