/** A small drawn set: 24px grid, square caps, consistent 2px stroke. */
const PATHS = {
  check: 'M4 13l5 5L20 6',
  cross: 'M5 5l14 14M19 5L5 19',
  half: 'M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0M12 4v16M12 8h6M12 12h8M12 16h6',
  void: 'M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0M6.5 17.5l11-11',
  next: 'M5 12h14M13 6l6 6-6 6',
  back: 'M19 12H5M11 6l-6 6 6 6',
  reopen: 'M5 12a7 7 0 1 0 2.2-5.1M7 3v4.500h4.500',
  undo: 'M9 5L4 10l5 5M4 10h10a6 6 0 0 1 0 12h-3',
  pause: 'M8 5v14M16 5v14',
  play: 'M7 5l12 7-12 7z',
  stop: 'M6 6h12v12H6z',
  lock: 'M6 11h12v9H6zM9 11V7a3 3 0 0 1 6 0v4',
  unlock: 'M6 11h12v9H6zM9 11V7a3 3 0 0 1 5.800-1',
  copy: 'M9 9h11v11H9zM5 15H4V4h11v1',
  qr: 'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h2v2M20 14v6h-6M18 18h2',
  screen: 'M3 5h18v11H3zM9 20h6M12 16v4',
  people: 'M5 20v-2a4 4 0 0 1 8 0v2M6 8a3 3 0 1 0 6 0a3 3 0 1 0-6 0M16 5a3 3 0 0 1 0 6M16 14c2 0 3 2 3 4v2',
  clock: 'M4 13a8 8 0 1 0 16 0a8 8 0 1 0-16 0M12 9v4l3 2M10 2h4',
  nolink: 'M10 14l-2 2a3.500 3.500 0 0 1-5-5l2-2M14 10l2-2a3.500 3.500 0 0 1 5 5l-2 2M4 4l16 16',
  alert: 'M12 4L2.500 20h19zM12 10v4M12 17v.500',
  info: 'M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0M12 11v5M12 8v.500',
  search: 'M4 10.500a6.500 6.500 0 1 0 13 0a6.500 6.500 0 1 0-13 0M15.500 15.500L20 20',
  keyboard: 'M3 6h18v12H3zM7 10h.500M11.700 10h.500M16.500 10h.500M8 14h8',
  expand: 'M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5',
  download: 'M12 4v11M7 10l5 5 5-5M4 20h16',
  sound: 'M4 9h4l5-4v14l-5-4H4zM16 9a4 4 0 0 1 0 6M19 6a8 8 0 0 1 0 12',
  mute: 'M4 9h4l5-4v14l-5-4H4zM17 9l5 6M22 9l-5 6',
  list: 'M8 6h12M8 12h12M8 18h12M4 6h.500M4 12h.500M4 18h.500',
  plus: 'M12 5v14M5 12h14',
  hand: 'M12 3v9M8 6v7M16 6v7M20 9v6a6 6 0 0 1-6 6h-1a6 6 0 0 1-5-3l-4-6 2-1.500 2 2.500',
} as const

export type IconName = keyof typeof PATHS

export function Icon({ name, size = 18 }: { name: IconName; size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="square" aria-hidden="true" focusable="false">
      <path d={PATHS[name]} />
    </svg>
  )
}
