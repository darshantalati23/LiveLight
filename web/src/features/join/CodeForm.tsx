import { useState } from 'react'
import { Button, Field } from '../../components/ui'
import { normaliseCode } from '../../services/mock/mockService'
import './join.css'

export function CodeForm({ initial = '', busy, autoFocus, onSubmit }: { initial?: string; busy?: boolean; autoFocus?: boolean; onSubmit: (code: string) => void }) {
  const [code, setCode] = useState(initial)
  const [error, setError] = useState('')
  return (
    <form
      noValidate
      onSubmit={(e) => {
        e.preventDefault()
        if (code.length < 5) return setError('Enter all 5 characters of the room code.')
        onSubmit(code)
      }}
    >
      <Field label="Room code" hint="Enter the code shown by your host." error={error || undefined}>
        {(p) => (
          <div className="codeform">
            <input
              {...p}
              className="input codeform__input"
              value={code}
              autoFocus={autoFocus}
              autoComplete="off"
              autoCapitalize="characters"
              autoCorrect="off"
              spellCheck={false}
              enterKeyHint="go"
              placeholder="•••••"
              onChange={(e) => {
                setError('')
                setCode(normaliseCode(e.target.value))
              }}
            />
            <Button type="submit" variant="primary" size="lg" disabled={busy}>
              {busy ? 'Checking…' : 'Join'}
            </Button>
          </div>
        )}
      </Field>
    </form>
  )
}
