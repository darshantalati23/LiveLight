import { Icon } from '../../components/Icon'
import type { BuzzerFace } from './participantView'
import './play.css'

/** The signature control: a cap that travels, in a bezel. */
export function Buzzer({ face, label, onPress, size }: { face: BuzzerFace; label: string; onPress?: () => void; size?: string }) {
  const live = face === 'live'
  return (
    <button
      type="button"
      className="buzzer"
      data-face={face}
      style={size ? { width: size } : undefined}
      aria-disabled={!live}
      aria-label={live ? 'Buzz' : `Buzzer: ${label}`}
      // Pointer-down is the fastest signal we get from a touch screen.
      onPointerDown={(e) => live && e.button === 0 && onPress?.()}
      // Keyboard and switch access arrive as a click with no pointer detail.
      onClick={(e) => live && e.detail === 0 && onPress?.()}
      onContextMenu={(e) => e.preventDefault()}
    >
      <span className="buzzer__cap">
        {face === 'locked' && <Icon name="lock" size={34} />}
        {face === 'right' && <Icon name="check" size={44} />}
        {face === 'nolink' && <Icon name="nolink" size={34} />}
        <span className="buzzer__label">{label}</span>
      </span>
    </button>
  )
}
