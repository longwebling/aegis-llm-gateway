import '@fontsource-variable/inter'
import '@fontsource-variable/jetbrains-mono'
import '@fontsource-variable/manrope'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import App from './App'
import { LiveEventsProvider } from './lib/live-events'
import Showcase from './pages/Showcase'
import './styles/globals.css'
import './styles/console.css'

const isShowcaseOnly = import.meta.env.VITE_SHOWCASE_ONLY === 'true'

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: 1,
      refetchOnWindowFocus: false,
      staleTime: 1500,
    },
  },
})

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    {isShowcaseOnly ? (
      <Showcase standalone />
    ) : (
      <QueryClientProvider client={queryClient}>
        <LiveEventsProvider>
          <App />
        </LiveEventsProvider>
      </QueryClientProvider>
    )}
  </StrictMode>,
)
