import { Button, CopyButton, Dialog, joinUrl, Qr } from '../../components/ui'
import { useHost } from './context'

export function JoinDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { room, can, send } = useHost()
  return (
    <Dialog title="Join this event" open={open} onClose={onClose} wide>
      <div className="joinbig">
        <Qr code={room.code} size="min(300px, 60vw)" />
        <div className="stack">
          <p>Scan the code, or go to <strong>{location.host}/join</strong> and enter</p>
          <span className="bigcode">{room.code}</span>
          {room.config.passcode && <p>Passcode: <strong className="code">{room.config.passcode}</strong></p>}
          <div className="row row--wrap">
            <CopyButton text={room.code} label="Copy code" />
            <CopyButton text={joinUrl(room.code)} label="Copy link" />
          </div>
          {can('display') && (
            <div>
              <Button variant="primary" icon="screen" onClick={() => void send({ type: 'display.set', patch: { scene: room.display.scene === 'join' ? 'auto' : 'join' } })}>
                {room.display.scene === 'join' ? 'Stop showing on the big screen' : 'Show on the big screen'}
              </Button>
            </div>
          )}
        </div>
      </div>
    </Dialog>
  )
}
