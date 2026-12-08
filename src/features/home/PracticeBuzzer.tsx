import { useEffect, useRef, useState } from 'react'
import { Button, SignalBar } from '../../components/ui'
import type { Tone } from '../../components/ui'
import { Buzzer } from '../play/Buzzer'
import type { BuzzerFace } from '../play/participantView'
import './home.css'

type Step = 'idle' | 'waiting' | 'open' | 'sending' | 'done' | 'early'

const COPY: Record<Step, { title: string; text: string; tone: Tone; face: BuzzerFace; label: string }> = {
  idle: { title: 'Try the buzzer', text: 'Open a practice round, then press as soon as the light turns green.', tone: 'off', face: 'idle', label: 'Wait' },
  waiting: { title: 'Get ready', text: 'The buzzer is closed. It opens in a moment.', tone: 'off', face: 'idle', label: 'Wait' },
  open: { title: 'Buzz now', text: 'Press the button, or the space bar.', tone: 'go', face: 'live', label: 'Buzz' },
  sending: { title: 'Sending your buzz…', text: 'In an event, the server decides who was first.', tone: 'hold', face: 'sending', label: 'Sending' },
  done: { title: 'You’re in', text: '', tone: 'hold', face: 'mine', label: 'You' },
  early: { title: 'Not open yet', text: 'A press before the green light is ignored.', tone: 'stop', face: 'locked', label: 'Locked' },
}

/** Entirely local: demonstrates the states a player will see. */
export function PracticeBuzzer() {
  const [step, setStep] = useState<Step>('idle')
  const [seconds, setSeconds] = useState(0)
  const openedAt = useRef(0)

  useEffect(() => {
    if (step !== 'waiting' && step !== 'sending') return
    const t = setTimeout(
      () => {
        if (step === 'waiting') {
          openedAt.current = performance.now()
          setStep('open')
        } else setStep('done')
      },
      step === 'waiting' ? 1200 + Math.random() * 2000 : 320,
    )
    return () => clearTimeout(t)
  }, [step])

  const press = () => {
    setSeconds((performance.now() - openedAt.current) / 1000)
    setStep('sending')
  }

  useEffect(() => {
    if (step !== 'open') return
    const onKey = (e: KeyboardEvent) => {
      if (e.code === 'Space' && !e.repeat && !(e.target instanceof Element && e.target.closest('input, textarea, select, a, button'))) {
        e.preventDefault()
        press()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })

  const copy = COPY[step]
  return (
    <section className="practice on-desk" aria-label="Practice buzzer">
      <SignalBar tone={copy.tone} segments={18} />
      <div className="practice__text" role="status">
        <h2>{copy.title}</h2>
        <p>{step === 'done' ? `${seconds.toFixed(2)} s after it opened, measured on this device.` : copy.text}</p>
      </div>
      <div
        className="practice__stage"
        onPointerDown={() => step === 'waiting' && setStep('early')}
      >
        <Buzzer face={copy.face} label={copy.label} onPress={press} size="min(220px, 60vw)" />
      </div>
      <Button block onClick={() => setStep('waiting')} disabled={step === 'waiting' || step === 'open' || step === 'sending'}>
        {step === 'idle' ? 'Open a practice round' : 'Again'}
      </Button>
    </section>
  )
}
