/** Accounts, co-hosts, templates, reports, replay and administration, each person in their own browser. */
import { randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import type { Page } from '@playwright/test'
import { expect, SETUP_CODE, test } from './backend'
import { buzz, createRoom, device, holdable, join, key, says, teamNames } from './people'

const PASSWORD = 'correct horse battery'

test.afterEach(async ({ browser }) => {
  await Promise.all(browser.contexts().map((context) => context.close()))
})

const shot = (page: Page, name: string) => page.screenshot({ path: `test-results/viewports/${name}.png`, fullPage: true })

async function register(page: Page, name: string) {
  const email = `${randomUUID()}@example.test`
  await page.goto('/account/register')
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Your name').fill(name)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Create account' }).click()
  await expect(page).toHaveURL('/workspace')
  return email
}

async function signIn(page: Page, email: string, then = '/workspace') {
  await page.goto('/account')
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Password').fill(PASSWORD)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page).toHaveURL(then)
}

async function finish(host: Page) {
  await host.getByRole('button', { name: 'Finish…' }).click()
  await host.getByRole('button', { name: 'Finish and show results' }).click()
  await expect(host.locator('.results__winner')).toBeVisible()
}

/** Invites from the crew panel and opens the link on the other device. */
async function bringIn(host: Page, helper: Page, name: string, role: string) {
  await host.getByLabel('Their name').fill(name)
  await host.getByLabel('Role', { exact: true }).last().selectOption(role)
  const answer = host.waitForResponse((r) => r.url().endsWith('/cohosts') && r.request().method() === 'POST')
  await host.getByRole('button', { name: 'Create invite link' }).click()
  const { token } = await (await answer).json()
  await expect(host.getByText(`Send this link to ${name}`)).toBeVisible()
  const path = `/cohost/${new URL(host.url()).pathname.slice(-5)}`
  await helper.goto(`${path}#${token}`)
  // The token must not stay where a screenshot or the history would show it.
  await expect(helper).toHaveURL(path)
  await helper.getByRole('button', { name: 'Accept and open the desk' }).click()
  await expect(helper.locator('.console__title')).toBeVisible()
  return token as string
}

test('A: an organiser reuses a multi-stage event through a template', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  const asha = await device(browser, baseURL, 390, 844)
  const email = await register(host, 'Priya')
  const code = await createRoom(host, 'Inter-house quiz', async () => {
    await host.locator('summary', { hasText: 'More stages' }).click()
    await host.getByRole('button', { name: 'Add stage' }).click()
    await host.getByLabel('Stage mode').selectOption('rebound')
    await host.getByRole('button', { name: 'Save as template' }).click()
    await expect(host.getByText('Template saved')).toBeVisible()
  })
  await join(asha, code, 'Asha')
  await host.getByRole('button', { name: 'Start competition' }).click()
  await key(host, 'Open buzzer').click()
  await buzz(asha).click()
  await key(host, 'Correct').click()
  await finish(host)

  // Another device, same account: the event and the template are both there.
  const tablet = await device(browser, baseURL, 768, 1024)
  await signIn(tablet, email)
  await expect(tablet.getByRole('row', { name: /Inter-house quiz/ })).toContainText('Finished')
  await shot(tablet, 'workspace-tablet')
  await tablet.getByRole('link', { name: 'Use template Inter-house quiz' }).click()
  await expect(tablet.getByLabel('Event name')).toHaveValue('Inter-house quiz')
  await tablet.getByRole('button', { name: 'Create and open lobby' }).click()
  await expect(tablet).toHaveURL(/\/host\/\w{5}$/)
  expect(tablet.url().slice(-5)).not.toBe(code)
  await expect(tablet.locator('.lobby__roster')).not.toContainText('Asha')
  await tablet.getByText('Stages', { exact: true }).click()
  await expect(tablet.locator('.lobby__roster')).toContainText('Semi-final')
})

test('B: a guest event is claimed and then opened from another browser', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  const code = await createRoom(host, 'Pub quiz')
  const email = await register(host, 'Priya')
  await host.getByRole('button', { name: 'Save to my account' }).click()
  await expect(host.getByRole('row', { name: /Pub quiz/ })).toBeVisible()

  const elsewhere = await device(browser, baseURL)
  await elsewhere.goto(`/host/${code}`)
  await expect(elsewhere.getByText('This browser isn’t hosting that room')).toBeVisible()
  await signIn(elsewhere, email)
  await elsewhere.getByRole('button', { name: 'Open lobby' }).click()
  await expect(elsewhere.locator('.bigcode')).toHaveText(code)
  // Signing out closes the desk, on this device only.
  const account = await elsewhere.context().newPage()
  await account.goto('/account')
  await account.getByRole('button', { name: 'Sign out' }).click()
  await expect(elsewhere.getByText('This browser isn’t hosting that room')).toBeVisible()
  await host.goto(`/host/${code}`)
  await expect(host.locator('.bigcode')).toHaveText(code)
})

test('C, G and H: a crew shares one event, one answer scores once, and a removed helper is out', async ({ browser, baseURL }) => {
  const [host, quizmaster, scorer, assistant] = await Promise.all([0, 1, 2, 3].map(() => device(browser, baseURL)))
  const asha = await device(browser, baseURL, 390, 844)
  const scorerScreen = await holdable(scorer)
  const code = await createRoom(host, 'Crew night')
  await join(asha, code, 'Asha')
  await host.getByText('Crew', { exact: true }).click()
  const used = await bringIn(host, quizmaster, 'Quinn', 'quizmaster')
  await bringIn(host, scorer, 'Meera', 'scorekeeper')
  await bringIn(host, assistant, 'Arun', 'assistant')

  // A link works once.
  const stranger = await device(browser, baseURL)
  await stranger.goto(`/cohost/${code}#${used}`)
  await stranger.getByRole('button', { name: 'Accept and open the desk' }).click()
  await expect(stranger.getByRole('alert')).toContainText('no longer works')

  // Each desk has its own controls, and none can invite or finish.
  await quizmaster.getByRole('button', { name: 'Start competition' }).click()
  await key(quizmaster, 'Open buzzer').click()
  await expect(key(scorer, 'Close buzzer')).toBeHidden()
  for (const page of [quizmaster, scorer, assistant]) {
    await expect(page.locator('.console__side')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Finish…' })).toBeHidden()
    await expect(page.locator('.console__side').getByText('Crew', { exact: true })).toBeHidden()
  }
  await assistant.getByRole('button', { name: 'Entries open' }).click()
  await expect(host.getByRole('button', { name: 'Entries locked' })).toBeVisible()

  // Two organisers judge the same answer. The scorer's desk is held one step behind, so both press
  // Correct on the same answer and the order is certain. Until Phase 5 both were clicked at once, and
  // on a slower engine the second button could vanish first (P4-005). Truly simultaneous judgements
  // are covered by CohostTest and ClusterTest against the real database.
  await buzz(asha).click()
  for (const page of [quizmaster, scorer]) await expect(key(page, 'Correct')).toBeEnabled()
  scorerScreen.hold()
  await key(quizmaster, 'Correct').click()
  await expect(asha.locator('.phone__score')).toHaveText('10')
  await key(scorer, 'Correct').click()
  await expect(scorer.getByText('Another organizer has already scored this answer')).toBeVisible()
  scorerScreen.release()
  await expect(key(scorer, 'Correct')).toBeHidden()
  await expect(quizmaster.getByText('Another organizer has already scored this answer')).toBeHidden()
  await expect(asha.locator('.phone__score')).toHaveText('10')
  await host.locator('.console__side').getByText(/^Score history/).click()
  await expect(host.locator('.console__side')).toContainText('Score history (1)')

  // Asha's phone drops out while the crew carries on, then catches up.
  await asha.context().setOffline(true)
  await expect(says(asha)).toHaveText('No connection')
  await key(quizmaster, 'Next question').click()
  await key(quizmaster, 'Open buzzer').click()
  await asha.context().setOffline(false)
  await expect(buzz(asha)).toBeVisible()

  // The host removes the quizmaster mid-question.
  await host.locator('.console__side').getByText('Crew', { exact: true }).click()
  await shot(host, 'crew-desktop')
  await shot(assistant, 'assistant-desktop')
  await host.getByRole('listitem').filter({ hasText: 'Quinn' }).getByRole('button', { name: 'Remove' }).click()
  await host.getByRole('button', { name: 'Remove co-host' }).click()
  await expect(quizmaster.getByText('You no longer have access to this competition')).toBeVisible()
  await quizmaster.reload()
  await expect(quizmaster.getByText('You no longer have access to this competition')).toBeVisible()
  await buzz(asha).click()
  await key(scorer, 'Incorrect').click()
  await expect(asha.locator('.phone__score')).toHaveText('5')
})

test('D and E: a team event reports, exports and replays what the ledger says', async ({ browser, baseURL }) => {
  const host = await device(browser, baseURL)
  const asha = await device(browser, baseURL, 390, 844)
  const bilal = await device(browser, baseURL, 360, 740)
  const code = await createRoom(host, 'House cup', async () => {
    await host.getByText('Teams', { exact: true }).first().click()
    await host.locator('summary', { hasText: 'Team names' }).or(host.locator('summary', { hasText: /^Teams/ })).first().click()
    await teamNames(host, ['Reds', 'Blues'])
    await host.getByLabel('Players choose their own team').check()
  })
  await join(asha, code, 'Asha', 'You can’t buzz')
  await join(bilal, code, 'Bilal', 'You can’t buzz')
  await asha.getByLabel('Your team').selectOption({ label: 'Reds' })
  await bilal.getByLabel('Your team').selectOption({ label: 'Blues' })
  await host.getByRole('button', { name: 'Start competition' }).click()
  for (const [player, verdict] of [[asha, 'Correct'], [bilal, 'Incorrect'], [asha, 'Partial']] as const) {
    await key(host, 'Open buzzer').click()
    await buzz(player).click()
    await key(host, verdict).click()
    await key(host, 'Next question').click()
  }
  await finish(host)

  await host.getByRole('link', { name: 'Full report' }).click()
  await expect(host.locator('.report__headline')).toHaveText('Reds won with 15 points.')
  await expect(host.getByRole('row', { name: /Reds/ }).first()).toContainText('1 / 2')
  await expect(host.getByRole('row', { name: /Asha/ }).first()).toContainText('+15')
  await shot(host, 'report-desktop')
  await host.locator('.report__downloads summary').click()
  const download = host.waitForEvent('download')
  await host.getByRole('link', { name: 'Score ledger' }).click()
  const csv = await readFile(await (await download).path(), 'utf8')
  expect(csv.trim().split('\r\n')).toHaveLength(4)
  expect(csv).toContain('Blues,Bilal,incorrect,-5,Host')

  // Somebody else's browser gets nothing.
  await bilal.goto(`/reports/${code}`)
  await expect(bilal.getByText('This report is for the event’s organisers')).toBeVisible()

  await host.getByRole('link', { name: 'Replay' }).click()
  const standings = host.locator('.replay__moment')
  await host.getByRole('button', { name: /Asha: correct/ }).click()
  await expect(standings).toContainText(/Reds\s*10/)
  await expect(standings).toContainText(/Blues\s*0/)
  await host.getByRole('button', { name: /Competition finished/ }).click()
  await expect(standings).toContainText(/Reds\s*15/)
  await expect(standings).toContainText(/Blues\s*-5/)
  await shot(host, 'replay-desktop')
  // Looking back changed nothing.
  await host.goto(`/host/${code}`)
  await expect(host.locator('.results__line')).toContainText('15 points')
})

test('F: an administrator suspends and restores a room, and nobody else can', async ({ browser, baseURL }) => {
  const admin = await device(browser, baseURL)
  const host = await device(browser, baseURL)
  const asha = await device(browser, baseURL, 390, 844)
  const code = await createRoom(host, 'Reported room')
  await join(asha, code, 'Asha')

  // The setup code works only on an empty database; later runs sign in instead.
  await admin.goto('/account/admin-setup')
  await admin.getByLabel('Setup code').fill(SETUP_CODE)
  await admin.getByLabel('Email').fill('admin@example.test')
  await admin.getByLabel('Your name').fill('Admin')
  await admin.getByLabel('Password').fill(PASSWORD)
  await admin.getByRole('button', { name: 'Create account' }).click()
  await expect(admin.getByRole('alert').or(admin.getByRole('heading', { name: 'Overview' }))).toBeVisible()
  if (await admin.getByRole('alert').isVisible()) await signIn(admin, 'admin@example.test')
  await admin.goto('/admin/rooms')
  await admin.getByLabel('Your password').fill(PASSWORD)
  await admin.getByRole('button', { name: 'Continue' }).click()

  await admin.getByLabel('Search rooms').fill(code)
  await admin.getByRole('row', { name: new RegExp(code) }).getByRole('button', { name: 'Inspect' }).click()
  await expect(admin.getByRole('dialog')).toContainText('Asha')
  await admin.getByLabel('Reason for suspending').fill('Offensive name')
  await admin.getByRole('button', { name: 'Suspend room' }).click()
  await expect(says(asha)).toHaveText('Event suspended')
  await expect(host.getByText('This room has been suspended')).toBeVisible()
  await admin.getByRole('link', { name: 'Audit history' }).click()
  await expect(admin.getByRole('row').nth(1)).toContainText(`room.suspended${code}Offensive name`)

  await shot(admin, 'audit-desktop')
  await admin.getByRole('link', { name: 'Platform settings' }).click()
  await expect(admin.getByLabel('Largest room')).toBeVisible()
  await shot(admin, 'settings-desktop')
  await admin.getByRole('link', { name: 'Overview' }).click()
  await expect(admin.getByText('Running for')).toBeVisible()
  await shot(admin, 'overview-desktop')
  await admin.getByRole('link', { name: 'Rooms', exact: true }).click()
  await admin.getByLabel('Search rooms').fill(code)
  await admin.getByRole('row', { name: new RegExp(code) }).getByRole('button', { name: 'Inspect' }).click()
  await admin.getByLabel('Reason for restoring').fill('Renamed')
  await admin.getByRole('button', { name: 'Restore room' }).click()
  await expect(says(asha)).toHaveText('You’re in')
  await expect(host.getByRole('button', { name: 'Start competition' })).toBeEnabled()

  await register(host, 'Curious')
  await host.goto('/admin/rooms')
  await expect(host.getByText('There’s nothing at this address')).toBeVisible()
  expect((await host.request.get('/api/v1/admin/rooms')).status()).toBe(404)
})

test('organiser pages fit from 360 to 1440 pixels without console errors', async ({ browser, baseURL }) => {
  test.setTimeout(180_000)
  const host = await device(browser, baseURL)
  const problems: string[] = []
  host.on('console', (m) => m.type() === 'error' && problems.push(m.text()))
  host.on('pageerror', (e) => problems.push(String(e)))
  await register(host, 'Priyadarshini Venkataraman')
  const code = await createRoom(host, 'Inter-college general knowledge championship')
  for (const path of ['/workspace', '/account', '/privacy', `/reports/${code}`, `/replay/${code}`, `/host/${code}`, `/create?from=${code}`]) {
    await host.goto(path)
    await expect(host.getByRole('status').filter({ hasText: /Loading|Building|Connecting/ })).toHaveCount(0)
    if (path.startsWith('/host')) await host.getByText('Crew', { exact: true }).click()
    for (const width of [360, 390, 768, 1024, 1366, 1440]) {
      await host.setViewportSize({ width, height: 800 })
      const overflow = await host.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
      expect.soft(overflow, `${path} at ${width}px scrolls sideways`).toBeLessThanOrEqual(0)
      await host.screenshot({ path: `test-results/viewports/organiser-${path.split(/[/?]/)[1]}-${width}.png`, fullPage: true })
    }
  }
  expect(problems).toEqual([])
})
