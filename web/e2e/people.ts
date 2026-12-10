/** Things people do, shared by the live tests. */
import type { Browser, Page } from '@playwright/test'
import { expect } from './backend'

/** A separate browser context: its own cookies and storage, like another person's device. */
export async function device(browser: Browser, baseURL: string | undefined, width = 1366, height = 800): Promise<Page> {
  const context = await browser.newContext({ baseURL, viewport: { width, height } })
  return context.newPage()
}

export async function createRoom(host: Page, name: string, advanced?: () => Promise<void>) {
  await host.goto('/create')
  if (advanced) await host.getByText('Advanced event').click()
  await host.getByLabel('Event name').fill(name)
  await advanced?.()
  await host.getByRole('button', { name: 'Create and open lobby' }).click()
  await expect(host).toHaveURL(/\/host\/\w{5}$/)
  await expect(host.getByRole('button', { name: 'Start competition' })).toBeVisible()
  return host.url().slice(-5)
}

export async function join(player: Page, code: string, name: string, waiting = 'You’re in') {
  await player.goto(`/join/${code}`)
  await player.getByLabel('Your name').fill(name)
  await player.getByRole('button', { name: 'Join event' }).click()
  await expect(player).toHaveURL(`/play/${code}`)
  await expect(says(player)).toHaveText(waiting)
}

/** Fills the create form's team names, one field each (they were one comma-separated field until IND-05). */
export async function teamNames(host: Page, names: string[]) {
  const fields = host.getByLabel(/^Team \d+ name$/)
  while ((await fields.count()) > names.length) await host.getByRole('button', { name: `Remove team ${await fields.count()}` }).click()
  while ((await fields.count()) < names.length) await host.getByRole('button', { name: 'Add a team' }).click()
  for (const [i, name] of names.entries()) await host.getByLabel(`Team ${i + 1} name`).fill(name)
}

export const says = (player: Page) => player.locator('.phone__state h1')
/** Matched from the start, because "Open buzzer" is also part of "Reopen buzzer". */
export const key = (host: Page, name: string) => host.locator('.desk__deck').getByRole('button', { name: new RegExp(`^${name}`) })
export const buzz = (player: Page) => player.getByRole('button', { name: 'Buzz', exact: true })
