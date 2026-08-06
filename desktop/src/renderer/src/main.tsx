import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'

import { App } from './presentation/App'
import './presentation/styles.css'

const container = document.getElementById('root')
if (container === null) throw new Error('Root element missing from index.html')

createRoot(container).render(
  <StrictMode>
    <App />
  </StrictMode>
)
