/**
 * Phase 4 audit IND-05 and IND-08, in a real browser with real storage: copying an event keeps
 * every team name exactly, and an unfinished form never keeps the room passcode, even across a reload.
 */
import { expect, test } from './backend'
import { device } from './people'

test.afterEach(async ({ browser }) => {
  await Promise.all(browser.contexts().map((context) => context.close()))
})

/** What a comma-separated field used to mangle: "Blue, Red" became "Blue  Red" and was saved as "Blue Red". */
const NAMES = ['Blue, Red', 'Élan d’Or', 'Team 🐝', 'Ünïcødé']

test('IND-05: a copied team event keeps every team name and the rest of its setup', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  await host.goto('/create')
  await host.getByRole('radio', { name: 'Advanced event' }).click()
  await host.getByLabel('Event name').fill('Names night')
  await host.getByRole('radio', { name: 'Teams' }).click()
  await host.locator('summary', { hasText: 'Teams' }).click()
  for (const [i, name] of NAMES.entries()) await host.getByLabel(`Team ${i + 1} name`).fill(name)
  await host.getByRole('button', { name: 'Create and open lobby' }).click()
  await expect(host).toHaveURL(/\/host\/\w{5}$/)
  const code = host.url().slice(-5)
  const original = await (await host.request.get(`/api/v1/rooms/${code}/setup`)).json()
  // The server lists teams in name order, so compare as a set.
  expect([...original.teamNames].sort()).toEqual([...NAMES].sort())

  // Copy it: the form shows each name in a field of its own, untouched, and creates an identical setup.
  await host.goto(`/create?from=${code}`)
  await host.locator('summary', { hasText: 'Teams' }).click()
  for (const [i, name] of original.teamNames.entries()) await expect(host.getByLabel(`Team ${i + 1} name`)).toHaveValue(name)
  await host.getByRole('button', { name: 'Create and open lobby' }).click()
  await expect(host).toHaveURL(/\/host\/\w{5}$/)
  const copy = host.url().slice(-5)
  expect(copy).not.toBe(code)
  const copied = await (await host.request.get(`/api/v1/rooms/${copy}/setup`)).json()
  // The whole supported setup, not only the names. "(copy)" marks the new name; nothing else differs.
  expect({ ...copied, name: original.name }).toEqual(original)
})

test('IND-08: an unfinished form keeps its choices across a reload, but never the passcode', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  await host.goto('/create')
  await host.getByRole('radio', { name: 'Advanced event' }).click()
  await host.getByLabel('Event name').fill('Draft night')
  await host.locator('summary', { hasText: 'Entry and privacy' }).click()
  await host.getByLabel('Room passcode').fill('tiger-7')
  // Storage as the browser holds it, not the form's state.
  const stored = async () => host.evaluate(() => JSON.stringify(Object.fromEntries(Object.entries(sessionStorage))) + JSON.stringify(Object.fromEntries(Object.entries(localStorage))))
  await expect.poll(stored).toContain('Draft night')
  expect(await stored()).not.toContain('tiger-7')

  await host.reload()
  await expect(host.getByLabel('Event name')).toHaveValue('Draft night')
  await host.locator('summary', { hasText: 'Entry and privacy' }).click()
  await expect(host.getByLabel('Room passcode')).toHaveValue('')

  // A draft saved by an earlier version, passcode and all, is cleaned the moment it is read.
  await host.evaluate(() => sessionStorage.setItem('livelight:live-draft', JSON.stringify({
    advanced: false, config: { name: 'Old draft', passcode: 'old-secret' }, teams: 'Blue, Red, Green', questions: 10, stages: [], mode: 'classic',
  })))
  await host.reload()
  await expect(host.getByLabel('Event name')).toHaveValue('Old draft')
  expect(await stored()).not.toContain('old-secret')

  // A created room takes the draft with it.
  await host.getByLabel('Event name').fill('Draft night')
  await host.getByRole('button', { name: 'Create and open lobby' }).click()
  await expect(host).toHaveURL(/\/host\/\w{5}$/)
  expect(await stored()).not.toContain('Draft night')
})
