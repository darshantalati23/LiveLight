import type { Browser, Page } from '@playwright/test'
import { expect, test } from './backend'

/** A separate browser context: its own cookies and storage, like another person's device. */
async function device(browser: Browser, baseURL: string | undefined, width = 1366, height = 800): Promise<Page> {
  const context = await browser.newContext({ baseURL, viewport: { width, height } })
  return context.newPage()
}

async function createRoom(host: Page, name: string, advanced?: () => Promise<void>) {
  await host.goto('/create')
  if (advanced) await host.getByText('Advanced event').click()
  await host.getByLabel('Event name').fill(name)
  await advanced?.()
  await host.getByRole('button', { name: 'Create and open lobby' }).click()
  await expect(host).toHaveURL(/\/host\/\w{5}$/)
  await expect(host.getByRole('button', { name: 'Start competition' })).toBeVisible()
  return host.url().slice(-5)
}

async function join(player: Page, code: string, name: string, waiting = 'You’re in') {
  await player.goto(`/join/${code}`)
  await player.getByLabel('Your name').fill(name)
  await player.getByRole('button', { name: 'Join event' }).click()
  await expect(player).toHaveURL(`/play/${code}`)
  await expect(says(player)).toHaveText(waiting)
}

const says = (player: Page) => player.locator('.phone__state h1')
/** Matched from the start, because "Open buzzer" is also part of "Reopen buzzer". */
const key = (host: Page, name: string) => host.locator('.desk__deck').getByRole('button', { name: new RegExp(`^${name}`) })
const buzz = (player: Page) => player.getByRole('button', { name: 'Buzz', exact: true })

test.afterEach(async ({ browser }) => {
  await Promise.all(browser.contexts().map((context) => context.close()))
})

test('a whole competition across four browsers, a lost phone and a server crash', async ({ browser, baseURL, backend }) => {
  // Includes a cold JVM boot after the crash, which can be slow on desktop runners.
  test.setTimeout(180_000)
  const host = await device(browser, baseURL)
  const asha = await device(browser, baseURL, 390, 844)
  const ravi = await device(browser, baseURL, 360, 740)
  const screen = await device(browser, baseURL, 1440, 810)

  const code = await createRoom(host, 'Physics final')
  const recoveryKey = await host.locator('.lobby__recovery .code').innerText()
  expect(recoveryKey).toMatch(/^\w{4}(-\w{4}){3}$/)
  await join(asha, code, 'Asha')
  await join(ravi, code, 'Ravi')
  await screen.goto(`/display/${code}`)
  await expect(screen.locator('.pj')).toContainText('2 joined')
  await asha.getByRole('button', { name: 'I’m ready' }).click()
  await expect(host.locator('.lobby__roster')).toContainText(/1 (of 2 )?ready/i)

  await host.getByRole('button', { name: 'Start competition' }).click()
  for (const player of [asha, ravi]) await expect(says(player)).toHaveText('Get ready')

  // Question 1: both press together. Every screen must name the same single winner.
  await key(host, 'Open buzzer').click()
  for (const player of [asha, ravi]) await expect(buzz(player)).toBeVisible()
  await Promise.all([asha, ravi].map((player) => buzz(player).dispatchEvent('pointerdown', { button: 0 })))
  const winner = await host.locator('.nameplate__name').innerText()
  const [first, second] = winner === 'Asha' ? [asha, ravi] : [ravi, asha]
  const loser = winner === 'Asha' ? 'Ravi' : 'Asha'
  await expect(says(first)).toHaveText('You’re in. Answer now')
  await expect(says(second)).toHaveText(new RegExp(`^${winner} (got in|buzzed) first$`))
  await expect(screen.locator('.pj-winner')).toHaveText(winner)

  await key(host, 'Correct').click()
  await expect(says(first)).toHaveText('Correct +10')
  await expect(first.locator('.phone__score')).toHaveText('10')
  await expect(second.locator('.phone__score')).toHaveText('0')
  await expect(host.locator('.console__side')).toContainText(winner)

  // The winner's phone loses its connection while the game moves on.
  await first.context().setOffline(true)
  await expect(says(first)).toHaveText('No connection')
  await expect(host.locator('.console__count')).toContainText('1/2')
  await key(host, 'Next question').click()
  await key(host, 'Open buzzer').click()
  await buzz(second).click()
  await expect(says(second)).toHaveText('You’re in. Answer now')
  await first.context().setOffline(false)
  await expect(says(first)).toHaveText(`${loser} buzzed first`)
  await expect(first.locator('.phone__eyebrow')).toContainText('Question 2')
  await key(host, 'Incorrect').click()
  await expect(second.locator('.phone__score')).toHaveText('-5')

  // The server dies. Screens say so, then recover by themselves with the same scores.
  await backend.kill()
  await expect(says(first)).toHaveText(/No connection|Reconnecting…/)
  await expect(screen.locator('.display-page__link')).toBeVisible()
  await backend.start()
  await expect(first.locator('.phone__head')).toContainText('Connected', { timeout: 30_000 })
  await expect(first.locator('.phone__score')).toHaveText('10')
  await expect(second.locator('.phone__score')).toHaveText('-5')
  await expect(key(host, 'Next question')).toBeEnabled({ timeout: 30_000 })
  await expect(screen.locator('.display-page__link')).toBeHidden({ timeout: 30_000 })

  // Question 3, played entirely by the new process.
  await key(host, 'Next question').click()
  await key(host, 'Open buzzer').click()
  await buzz(first).click()
  await key(host, 'Correct').click()
  await expect(first.locator('.phone__score')).toHaveText('20')

  await host.getByRole('button', { name: 'Finish…' }).click()
  await host.getByRole('button', { name: 'Finish and show results' }).click()
  await expect(host.locator('.results__winner')).toHaveText(winner)
  await expect(screen.locator('.pj-podium li').first()).toContainText('20')
  for (const player of [first, second]) await expect(says(player)).toHaveText('That’s the finish')

  // Reloading finds the same result, and the recovery key moves the room elsewhere.
  await host.reload()
  await expect(host.locator('.results__line')).toContainText('20 points')
  const laptop = await device(browser, baseURL)
  await laptop.goto(`/recover?code=${code}`)
  await laptop.getByLabel('Recovery key').fill(recoveryKey)
  await laptop.getByRole('button', { name: 'Recover event' }).click()
  await expect(laptop.locator('.results__winner')).toHaveText(winner)
  await expect(host.locator('.results__winner')).toBeHidden()
})

test('live Ranked recovers its queue after a server restart and advances the next answer', async ({ browser, baseURL, backend }, testInfo) => {
  test.setTimeout(180_000)
  const host = await device(browser, baseURL)
  const asha = await device(browser, baseURL, 360)
  const bijal = await device(browser, baseURL, 390)
  const charu = await device(browser, baseURL, 768)
  const screen = await device(browser, baseURL, 1440)
  const audience = await device(browser, baseURL, 1024)
  const pageErrors: string[] = []
  for (const page of [host, asha, bijal, charu, screen, audience]) page.on('pageerror', (error) => pageErrors.push(error.message))
  const code = await createRoom(host, 'Ranked science', async () => {
    await host.getByText('Competition', { exact: true }).click()
    await host.getByLabel('Buzzer mode').selectOption('ranked')
    await host.getByLabel('Capture window (seconds)').fill('5')
  })
  await Promise.all([join(asha, code, 'Asha'), join(bijal, code, 'Bijal'), join(charu, code, 'Charu')])
  await Promise.all([screen.goto(`/display/${code}`), audience.goto(`/watch/${code}`)])
  await host.getByRole('button', { name: 'Start competition' }).click()
  await key(host, 'Open buzzer').click()
  await buzz(asha).dispatchEvent('pointerdown', { button: 0 })
  await expect(says(asha)).toHaveText('You’re 1st in line')
  await expect(key(host, 'Correct')).toHaveCount(0)
  await buzz(bijal).dispatchEvent('pointerdown', { button: 0 })
  await expect(says(bijal)).toHaveText('You’re 2nd in line')
  await buzz(charu).dispatchEvent('pointerdown', { button: 0 })
  await expect(host.locator('.queue__name')).toHaveText(['Asha', 'Bijal', 'Charu'])
  await backend.kill()
  await expect(says(asha)).toHaveText(/No connection|Reconnecting…/)
  await backend.start()
  await expect(host.locator('.queue__name')).toHaveText(['Asha', 'Bijal', 'Charu'], { timeout: 30_000 })
  await expect(screen.locator('.pj-winner')).toHaveText('Asha')
  await expect(key(host, 'Incorrect')).toBeEnabled()
  await host.screenshot({ path: testInfo.outputPath('ranked-host.png') })
  await key(host, 'Incorrect').click()
  await expect(says(bijal)).toHaveText('You’re in. Answer now')
  await expect(screen.locator('.pj-winner')).toHaveText('Bijal')
  await key(host, 'Correct').click()
  await expect(bijal.locator('.phone__score')).toHaveText('10')
  await expect(asha.locator('.phone__score')).toHaveText('-5')
  await expect(audience.getByText('Bijal', { exact: true }).first()).toBeVisible()
  expect(pageErrors).toEqual([])
})

test('live team Rebound scores teams and records the captain who answered', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  const meera = await device(browser, baseURL, 390)
  const aarav = await device(browser, baseURL, 390)
  const jay = await device(browser, baseURL, 360)
  const rohan = await device(browser, baseURL, 390)
  const nisha = await device(browser, baseURL, 390)
  const diya = await device(browser, baseURL, 360)
  const code = await createRoom(host, 'Team challenge', async () => {
    await host.getByRole('radio', { name: 'Teams', exact: true }).click()
    await host.getByText('Competition', { exact: true }).click()
    await host.getByLabel('Buzzer mode').selectOption('rebound')
    await host.locator('summary').filter({ hasText: /^Teams/ }).click()
    await host.getByLabel('Team names').fill('Alpha, Beta, Gamma')
    await host.getByLabel('Who may buzz').selectOption('captain')
  })
  await Promise.all([
    join(meera, code, 'Meera', 'You can’t buzz'), join(aarav, code, 'Aarav', 'You can’t buzz'),
    join(jay, code, 'Jay', 'You can’t buzz'), join(rohan, code, 'Rohan', 'You can’t buzz'),
    join(nisha, code, 'Nisha', 'You can’t buzz'), join(diya, code, 'Diya', 'You can’t buzz'),
  ])
  for (const [player, team] of [
    [meera, 'Alpha'], [aarav, 'Alpha'], [jay, 'Beta'], [rohan, 'Beta'], [nisha, 'Gamma'], [diya, 'Gamma'],
  ] as const) {
    await player.getByLabel('Your team').selectOption({ label: team })
    await expect(player.locator('.phone__who')).toContainText(team)
  }
  await host.getByRole('radio', { name: 'Teams', exact: true }).click()
  for (const [team, captain] of [['Alpha', 'Meera'], ['Beta', 'Jay'], ['Gamma', 'Nisha']]) {
    await host.getByLabel(`Captain for ${team}`).selectOption({ label: captain })
  }
  await host.getByRole('button', { name: 'Start competition' }).click()
  await key(host, 'Open buzzer').click()
  await expect(aarav.locator('.phone__state')).toContainText('Only your team captain can buzz')
  await buzz(meera).dispatchEvent('pointerdown', { button: 0 })
  await expect(host.locator('.nameplate__name')).toHaveText('Alpha')
  await key(host, 'Incorrect').click()
  await key(host, 'Reopen buzzer').click()
  await expect(aarav.locator('.phone__state')).toContainText('Your team already attempted this question')
  await expect(jay.locator('.phone__eyebrow')).toContainText('Question 1 · attempt 2')
  await buzz(jay).dispatchEvent('pointerdown', { button: 0 })
  await expect(host.locator('.nameplate__name')).toHaveText('Beta')
  await key(host, 'Correct').click()
  for (const [player, score] of [[meera, '-5'], [aarav, '-5'], [jay, '10'], [rohan, '10'], [nisha, '0'], [diya, '0']] as const)
    await expect(player.locator('.phone__score')).toHaveText(score)
  await host.getByText('Score history (2)').click()
  await expect(host.getByRole('row').filter({ hasText: 'Alpha' })).toContainText('Meera')
  await expect(host.getByRole('row').filter({ hasText: 'Beta' })).toContainText('Jay')
})

test('live qualification advances three stages with different modes and scores', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  const asha = await device(browser, baseURL, 390)
  const bijal = await device(browser, baseURL, 360)
  const code = await createRoom(host, 'Three stages', async () => {
    await host.getByText('Competition', { exact: true }).click()
    await host.getByLabel('Planned questions').fill('1')
    await host.getByText('More stages', { exact: true }).click()
    await host.getByRole('button', { name: 'Add stage' }).click()
    await host.getByRole('button', { name: 'Add stage' }).click()
    await host.getByLabel('Stage mode').nth(0).selectOption('ranked')
    await host.getByLabel('Stage mode').nth(1).selectOption('rebound')
    await host.getByLabel('Suggested qualifiers from the first stage').fill('1')
  })
  await Promise.all([join(asha, code, 'Asha'), join(bijal, code, 'Bijal')])
  await host.getByRole('radio', { name: 'Stages', exact: true }).click()
  const semifinal = host.locator('li').filter({ has: host.locator('summary').filter({ hasText: 'Semi-final' }) })
  await semifinal.locator('summary').click()
  await semifinal.getByLabel('Correct points').fill('15')
  await semifinal.getByLabel('Capture window (ms)').fill('300')
  await semifinal.getByRole('button', { name: 'Save stage' }).click()
  await host.getByRole('button', { name: 'Start competition' }).click()
  await key(host, 'Open buzzer').click()
  await buzz(asha).dispatchEvent('pointerdown', { button: 0 })
  await key(host, 'Correct').click()
  await key(host, 'End stage').click()
  await host.getByRole('button', { name: 'Advance 1 and start Semi-final' }).click()
  await expect(bijal.locator('.phone__state')).toContainText('did not qualify')
  await key(host, 'Open buzzer').click()
  await buzz(asha).dispatchEvent('pointerdown', { button: 0 })
  await key(host, 'Correct').click()
  await expect(asha.locator('.phone__score')).toHaveText('25')
  await host.getByRole('radio', { name: 'Stages', exact: true }).click()
  await host.getByRole('button', { name: 'End this stage and choose qualifiers' }).click()
  await host.getByRole('button', { name: 'Advance 1 and start Final' }).click()
  await key(host, 'Open buzzer').click()
  await buzz(asha).dispatchEvent('pointerdown', { button: 0 })
  await key(host, 'Partial').click()
  await expect(asha.locator('.phone__score')).toHaveText('30')
  await host.getByRole('button', { name: 'Finish…' }).click()
  await host.getByRole('button', { name: 'Finish and show results' }).click()
  await expect(host.locator('.results__winner')).toHaveText('Asha')
})

test('hidden scores never reach a player or the big screen', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  const asha = await device(browser, baseURL, 390, 844)
  const screen = await device(browser, baseURL)
  const received: string[] = []
  for (const page of [asha, screen]) {
    page.on('websocket', (ws) => ws.on('framereceived', (f) => received.push(String(f.payload))))
    page.on('response', async (r) => r.url().includes('/api/') && received.push(await r.text().catch(() => '')))
  }

  const code = await createRoom(host, 'Secret scores', async () => {
    await host.getByText('Scoreboard and audience').click()
    await host.getByLabel('Players see scores').selectOption('hidden')
  })
  await join(asha, code, 'Asha')
  await screen.goto(`/display/${code}`)
  await host.getByRole('button', { name: 'Start competition' }).click()
  await key(host, 'Open buzzer').click()
  await buzz(asha).click()
  await key(host, 'Correct').click()
  await expect(says(asha)).toHaveText(/^Correct/)
  await expect(asha.locator('.phone__foot')).toContainText('Scores are hidden')
  await expect(screen.locator('.pj-winner')).toHaveText('Asha')

  const snapshots = received.filter((m) => m.includes('room.snapshot')).map((m) => JSON.parse(m).payload.game)
  expect(snapshots.length).toBeGreaterThan(4)
  for (const game of snapshots) {
    expect(game.standings).toBeNull()
    expect(game.round.buzz?.points ?? null).toBeNull()
  }
  expect(received.join()).not.toMatch(/recoveryKey|"delta"/)
})

test('without a server, nothing is simulated', async ({ page }) => {
  await page.route('**/api/**', (route) => route.abort())
  await page.goto('/create')
  await page.getByLabel('Event name').fill('Nowhere')
  await page.getByRole('button', { name: 'Create and open lobby' }).click()
  await expect(page.getByRole('alert')).toContainText('The room wasn’t created')
  await expect(page.getByLabel('Event name')).toHaveValue('Nowhere')
  await expect(page).toHaveURL('/create')
  await expect(page.getByRole('button', { name: 'Create and open lobby' })).toBeEnabled()
})

test('every live screen fits from 360 to 1440 pixels', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  const player = await device(browser, baseURL)
  const screen = await device(browser, baseURL)
  const visitor = await device(browser, baseURL)
  const pages = { host, player, screen, visitor }

  const check = async (moment: string) => {
    for (const [width, height] of [[360, 740], [390, 844], [768, 1024], [1024, 768], [1366, 768], [1440, 900]]) {
      for (const [who, page] of Object.entries(pages)) {
        await page.setViewportSize({ width, height })
        const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
        expect.soft(overflow, `${moment}, ${who} at ${width}px scrolls sideways`).toBeLessThanOrEqual(0)
        await page.screenshot({ path: `test-results/viewports/${moment}-${who}-${width}.png` })
      }
    }
  }

  await visitor.goto('/')
  const code = await createRoom(host, 'Inter-college general knowledge championship')
  await join(player, code, 'Venkatanarasimharajuvari')
  await screen.goto(`/display/${code}`)
  await expect(screen.locator('.pj')).toContainText('1 joined')
  await check('lobby')

  await visitor.goto(`/join/${code}`)
  await expect(visitor.getByLabel('Your name')).toBeVisible()
  await host.getByRole('button', { name: 'Start competition' }).click()
  await key(host, 'Open buzzer').click()
  await expect(buzz(player)).toBeVisible()
  await check('open')

  await visitor.goto(`/watch/${code}`)
  await buzz(player).click()
  await expect(key(host, 'Incorrect')).toBeVisible()
  await expect(screen.locator('.pj-winner')).toBeVisible()
  await check('answering')

  await key(host, 'Correct').click()
  await host.getByRole('button', { name: 'Finish…' }).click()
  await host.getByRole('button', { name: 'Finish and show results' }).click()
  await expect(screen.locator('.pj-podium')).toBeVisible()
  await visitor.goto('/create')
  await expect(host.locator('.results__winner')).toBeVisible()
  await check('finished')
})
