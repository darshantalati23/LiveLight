import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { Notice } from './ui'

interface Toast {
  id: number
  title: string
  text?: string
  tone?: 'stop' | 'hold' | 'go'
}

type Push = (toast: Omit<Toast, 'id'>) => void

const ToastContext = createContext<Push>(() => {})

export const useToast = () => useContext(ToastContext)

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([])
  const nextId = useRef(0)
  const region = useRef<HTMLDivElement>(null)
  const newest = toasts.at(-1)?.id

  // Modal dialogs sit in the top layer; re-showing puts messages above them.
  useEffect(() => {
    const el = region.current
    if (!el?.showPopover) return
    if (el.matches(':popover-open')) el.hidePopover()
    el.showPopover()
  }, [newest])

  const push = useCallback<Push>((toast) => {
    const id = ++nextId.current
    setToasts((list) => [...list.filter((t) => t.title !== toast.title).slice(-2), { ...toast, id }])
    setTimeout(() => setToasts((list) => list.filter((t) => t.id !== id)), 5000)
  }, [])
  return (
    <ToastContext.Provider value={push}>
      {children}
      <div className="toasts" aria-live="polite" ref={region} popover="manual">
        {toasts.map((t) => (
          <Notice key={t.id} tone={t.tone} title={t.title}>
            {t.text}
          </Notice>
        ))}
      </div>
    </ToastContext.Provider>
  )
}
