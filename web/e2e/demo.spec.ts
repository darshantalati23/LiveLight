import type { BrowserContext, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

// The demonstration shares one browser's storage between tabs, so here each tab is a person.

const says = (player: Page) => player.locator('.phone__state h1')
const key = (host: Page, name: string) => host.locator('.desk__deck').getByRole('button', { name: new RegExp(`^${name}`) })
const buzz = (player: Page) => player.getByRole('button', { name: 'Buzz', exact: true })

async function setUp(context: BrowserContext, mode: 'classic' | 'ranked' | 'rebound') {
  const faults = await context.newPage()
  await faults.goto('/dev/scenarios')
  await faults.getByLabel('Join new lobbies automatically').uncheck()
  await faults.getByRole('radiogroup', { name: 'Demo buzzing' }).getByText('Off').click()

  const host = await context.newPage()
  await host.goto('/create')
  await host.getByText('Advanced event').click()
  await host.getByLabel('Event name').fill(`Demo ${mode}`)
  await host.locator('summary', { hasText: 'Competition' }).click()
  await host.getByLabel('Buzzer mode').selectOption(mode)
  if (mode === 'ranked') await host.getByLabel('Capture window (seconds)').fill('15')
  await host.getByRole('button', { name: 'Create and open lobby' }).click()
  await expect(host).toHaveURL(/\/host\/\w{5}$/)
  const code = host.url().slice(-5)

  const join = async (name: string) => {
    const player = await context.newPage()
    await player.goto(`/join/${code}`)
    await player.getByLabel('Your name').fill(name)
    await player.getByRole('button', { name: 'Join event' }).click()
    await expect(says(player)).toHaveText('You’re in')
    return player
  }
  const asha = await join('Asha')
  const ravi = await join('Ravi')
  const screen = await context.newPage()
  await screen.goto(`/display/${code}`)
  await host.getByRole('button', { name: 'Start competition' }).click()
  await key(host, 'Open buzzer').click()
  return { faults, host, asha, ravi, screen, code }
}

test('classic: first press wins, scores, and the projector follows', async ({ context }) => {
  const { faults, host, asha, ravi, screen, code } = await setUp(context, 'classic')
  await buzz(asha).click()
  await expect(says(asha)).toHaveText('You’re in. Answer now')
  await expect(says(ravi)).toHaveText('Asha buzzed first')
  await expect(screen.locator('.pj-winner')).toHaveText('Asha')
  await key(host, 'Correct').click()
  await expect(asha.locator('.phone__score')).toHaveText('10')

  // Simulated connection loss.
  await faults.getByLabel('Room', { exact: true }).selectOption(code)
  const row = faults.getByRole('row', { name: /Ravi/ })
  await row.getByRole('button', { name: 'Drop connection' }).click()
  await expect(says(ravi)).toHaveText('No connection')
  await key(host, 'Next question').click()
  await row.getByRole('button', { name: 'Restore' }).click()
  await expect(says(ravi)).toHaveText('Get ready')
})

test('ranked: a miss passes to the next in line', async ({ context }) => {
  const { host, asha, ravi } = await setUp(context, 'ranked')
  await buzz(asha).click()
  await buzz(ravi).click()
  await expect(says(ravi)).toHaveText('You’re 2nd in line')
  await key(host, 'Incorrect').click()
  await expect(says(ravi)).toHaveText('You’re in. Answer now')
})

test('rebound: the question reopens without whoever missed', async ({ context }) => {
  const { host, asha, ravi } = await setUp(context, 'rebound')
  await buzz(asha).click()
  await key(host, 'Incorrect').click()
  await key(host, 'Reopen buzzer').click()
  await expect(says(asha)).toHaveText(/can’t buzz|Not this time/)
  await buzz(ravi).click()
  await key(host, 'Correct').click()
  await expect(ravi.locator('.phone__score')).toHaveText('10')
})
