import { useLayoutEffect, useRef, useState } from 'react'
import type { ReactNode } from 'react'

/** Renders children at a fixed design size and scales them to the container. */
export function Scaled({ width, height, label, children, className = '' }: { width: number; height: number; label: string; children: ReactNode; className?: string }) {
  const ref = useRef<HTMLDivElement>(null)
  const [scale, setScale] = useState(0)
  useLayoutEffect(() => {
    const el = ref.current!
    const measure = () => setScale(Math.min(1, el.clientWidth / width))
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(el)
    return () => observer.disconnect()
  }, [width])
  return (
    <div ref={ref} className={className} style={{ maxWidth: width, width: '100%' }} role="img" aria-label={label}>
      <div style={{ height: height * scale, width: width * scale, overflow: 'hidden' }}>
        <div inert style={{ width, height, transform: `scale(${scale})`, transformOrigin: 'top left', overflow: 'hidden' }}>
          {children}
        </div>
      </div>
    </div>
  )
}
