import { app, shell, BrowserWindow } from 'electron'
import { join } from 'path'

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
      preload: join(__dirname, '../preload/index.js'),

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
  createWindow()

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow()
  })
})

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit()
})
