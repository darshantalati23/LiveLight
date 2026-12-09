/**
 * The distributed demonstration: a whole team competition through nginx and three
 * server replicas started with Docker Compose, while one replica is killed, Redis is
 * paused and a co-host is removed. Runs only when LIVELIGHT_CLUSTER_URL is set; see
 * docs/testing.md. Each screen's replica is read from its live messages, which name
 * the replica when LIVELIGHT_DIAGNOSTICS is on.
 */
import { execFileSync } from 'node:child_process'
import { expect, test } from '@playwright/test'
import type { Page } from '@playwright/test'
import { buzz, device, join, key, says } from './people'

const PROJECT = process.env.LIVELIGHT_CLUSTER_PROJECT ?? 'livelight-p4'
const docker = (...args: string[]) => execFileSync('docker', args, { encoding: 'utf8' }).trim()
const compose = (...args: string[]) => docker('compose', '-p', PROJECT, ...args)

/** Which replica each screen is talking to now. Reconnecting updates it. */
const replicaOf = new Map<Page, string>()
function track(page: Page) {
  page.on('websocket', (ws) =>
    ws.on('framereceived', ({ payload }) => {
      const message = JSON.parse(String(payload)) as { kind: string; instance?: string }
      if (message.kind === 'event' && message.instance) replicaOf.set(page, message.instance)
    }),
  )
  return page
}

/** Docker names a container's host after its id, which is what a replica calls itself. */
function containerOf(instance: string) {
  const line = docker('ps', '--filter', `label=com.docker.compose.project=${PROJECT}`, '--format', '{{.ID}} {{.Names}}')
    .split('\n').find((l) => l.startsWith(instance.slice(0, 12)))
  if (!line) throw new Error(`No container for ${instance}`)
  return line.split(' ')[1]
}

const STAGE = { questions: 3, captureMs: 1500, qualifyCount: 2, teamPolicy: 'any', scoring: { correct: 10, incorrect: -5, partial: 5 } }

test('a team competition survives a dead replica, a paused Redis and a removed co-host', async ({ browser, baseURL }) => {
  test.setTimeout(420_000)
  const host = track(await device(browser, baseURL))
  const cohost = track(await device(browser, baseURL))
  const screen = track(await device(browser, baseURL, 1440, 810))
  const [asha, ben, chen, dia] = await Promise.all([0, 1, 2, 3].map(async () => track(await device(browser, baseURL, 390, 844))))

  // The host creates a three-stage team event, Classic then Ranked then Rebound.
  await host.goto('/')
  const created = await host.request.post('/api/v1/rooms', {
    headers: { Origin: baseURL! },
    data: {
      name: 'Cluster cup', capacity: 50, lateJoin: true, requireApproval: false, passcode: '', leaderboard: 'live', spectators: true,
      questionSeconds: 0, answerSeconds: 0, questions: 3, scoring: STAGE.scoring, participation: 'team', selfSelectTeams: true,
      teamNames: ['Red', 'Blue'],
      stages: [
        // "End stage" is offered on a stage's last question, so each has exactly as many as the script plays.
        { ...STAGE, name: 'Opening', mode: 'classic', questions: 1 },
        { ...STAGE, name: 'Middle', mode: 'ranked', questions: 3 },
        { ...STAGE, name: 'Final', mode: 'rebound', questions: 1 },
      ],
    },
  })
  expect(created.status()).toBe(201)
  const { code } = (await created.json()) as { code: string }
  await host.goto(`/host/${code}`)
  await expect(host.getByRole('button', { name: 'Start competition' })).toBeVisible()

  for (const [player, name, team] of [[asha, 'Asha', 'Red'], [ben, 'Ben', 'Red'], [chen, 'Chen', 'Blue'], [dia, 'Dia', 'Blue']] as const) {
    await join(player, code, name, 'You can’t buzz')
    await player.getByLabel('Your team').selectOption({ label: team })
    await expect(player.locator('.phone__who')).toContainText(team)
  }
  await screen.goto(`/display/${code}`)

  // A scorekeeper joins through a link; their desk is moved until it sits on another replica than the host's.
  const invited = await host.request.post(`/api/v1/rooms/${code}/cohosts`, {
    headers: { Origin: baseURL! }, data: { name: 'Meera', role: 'scorekeeper', permissions: ['adjudicate', 'award', 'correct', 'history'] },
  })
  const { token } = (await invited.json()) as { token: string }
  await cohost.goto(`/cohost/${code}#${token}`)
  await cohost.getByRole('button', { name: 'Accept and open the desk' }).click()
  await expect(cohost.getByRole('region', { name: 'Participants' })).toBeVisible()
  for (let i = 0; i < 6 && replicaOf.get(cohost) === replicaOf.get(host); i++) {
    await cohost.reload()
    await expect(cohost.getByRole('region', { name: 'Participants' })).toBeVisible()
  }
  await expect.poll(() => replicaOf.size).toBe(7)
  const used = new Set(replicaOf.values())
  console.log('Replicas in use:', [...replicaOf.entries()].map(([p, r]) => `${[host, cohost, screen, asha, ben, chen, dia].indexOf(p)}→${r}`).join(' '))
  expect(used.size).toBeGreaterThanOrEqual(2)
  expect(replicaOf.get(cohost)).not.toBe(replicaOf.get(host))

  // Classic: two teams press at once through different replicas; one wins everywhere.
  await host.getByRole('button', { name: 'Start competition' }).click()
  await key(host, 'Open buzzer').click()
  await expect(buzz(asha)).toBeVisible()
  await expect(buzz(chen)).toBeVisible()
  await Promise.all([buzz(asha).dispatchEvent('pointerdown', { button: 0 }), buzz(chen).dispatchEvent('pointerdown', { button: 0 })])
  const classicWinner = (await host.locator('.nameplate__name').textContent())!.trim()
  expect(['Red', 'Blue']).toContain(classicWinner)
  await expect(screen.locator('main')).toContainText(classicWinner)
  await key(cohost, 'Correct').click()
  const [winners, losers] = classicWinner === 'Red' ? [[asha, ben], [chen, dia]] : [[chen, dia], [asha, ben]]
  for (const p of winners) await expect(p.locator('.phone__score')).toHaveText('10')
  for (const p of losers) await expect(p.locator('.phone__score')).toHaveText('0')

  // Ranked: both teams queue; the first answer is wrong, the second right.
  await key(host, 'End stage').click()
  await host.getByRole('button', { name: 'Advance 2 and start Middle' }).click()
  await key(host, 'Open buzzer').click()
  await expect(buzz(ben)).toBeVisible()
  await buzz(ben).dispatchEvent('pointerdown', { button: 0 })
  await expect(says(ben)).toContainText('1st')
  await buzz(dia).dispatchEvent('pointerdown', { button: 0 })
  await expect(key(host, 'Incorrect')).toBeEnabled({ timeout: 10_000 })
  await key(host, 'Incorrect').click()
  await key(host, 'Correct').click()
  await expect(dia.locator('.phone__score')).toHaveText(classicWinner === 'Blue' ? '20' : '10')

  // The replica serving Asha dies. Her phone reconnects through another, as the same person.
  const victim = replicaOf.get(asha)!
  docker('kill', containerOf(victim))
  await expect(says(asha)).not.toHaveText('No connection', { timeout: 30_000 })
  await expect(asha.locator('.phone__who')).toContainText('Asha')
  await expect.poll(() => replicaOf.get(asha), { timeout: 30_000 }).not.toBe(victim)
  await expect(host.locator('.desk__deck')).toBeVisible({ timeout: 30_000 })
  await key(host, 'Next question').click()
  await key(host, 'Open buzzer').click()
  await expect(buzz(asha)).toBeVisible({ timeout: 15_000 })
  await buzz(asha).dispatchEvent('pointerdown', { button: 0 })
  await expect(key(host, 'Correct')).toBeEnabled({ timeout: 10_000 })
  await key(host, 'Correct').click()

  // Redis is paused: every screen says updates may lag, and play goes on from the database.
  const redis = compose('ps', '-q', 'redis')
  docker('pause', redis)
  try {
    await expect(asha.locator('.phone__head')).toContainText('Slow updates', { timeout: 20_000 })
    await expect(host.getByText('Live updates may lag')).toBeVisible({ timeout: 20_000 })
    await key(host, 'Next question').click()
    await key(host, 'Open buzzer').click()
    await expect(buzz(chen)).toBeVisible({ timeout: 10_000 })
    await key(host, 'Close buzzer').click()
  } finally {
    docker('unpause', redis)
  }
  await expect(asha.locator('.phone__head')).toContainText('Connected', { timeout: 30_000 })

  // Meera is removed by the host while her desk is open on another replica.
  await host.getByText('Crew', { exact: true }).click()
  await host.getByRole('listitem').filter({ hasText: 'Meera' }).getByRole('button', { name: 'Remove' }).click()
  await host.getByRole('button', { name: 'Remove co-host' }).click()
  await expect(cohost.getByText('You no longer have access to this competition')).toBeVisible({ timeout: 15_000 })
  const refused = await cohost.request.get(`/api/v1/rooms/${code}/snapshot?role=cohost`)
  expect(refused.status()).toBe(401)

  // Rebound: Red misses, the question reopens without Red, Blue answers.
  await key(host, 'End stage').click()
  await host.getByRole('button', { name: 'Advance 2 and start Final' }).click()
  await key(host, 'Open buzzer').click()
  await expect(buzz(asha)).toBeVisible({ timeout: 10_000 })
  await buzz(asha).dispatchEvent('pointerdown', { button: 0 })
  await key(host, 'Incorrect').click()
  await key(host, 'Reopen buzzer').click()
  await expect(ben.locator('.phone__state')).toContainText('Your team already attempted this question')
  await expect(buzz(chen)).toBeVisible()
  await buzz(chen).dispatchEvent('pointerdown', { button: 0 })
  await key(host, 'Correct').click()

  // The end, then the report, then the whole server side restarted: the results stay.
  await host.getByRole('button', { name: 'Finish…' }).click()
  await host.getByRole('button', { name: 'Finish and show results' }).click()
  const champion = (await host.locator('.results__winner').textContent())!.trim()
  await host.goto(`/reports/${code}`)
  await expect(host.locator('main')).toContainText(champion)
  const before = await host.request.get(`/api/v1/rooms/${code}/export/standings.csv`)
  expect(before.status()).toBe(200)
  const standings = await before.text()
  await host.goto(`/replay/${code}`)
  await expect(host.getByText('Replay · read only')).toBeVisible()

  compose('restart', 'server')
  await expect.poll(async () => (await host.request.get('/healthz').catch(() => null))?.status(), { timeout: 120_000, intervals: [2_000] }).toBe(200)
  const after = await host.request.get(`/api/v1/rooms/${code}/export/standings.csv`)
  expect(await after.text()).toBe(standings)
  await host.goto(`/reports/${code}`)
  await expect(host.locator('main')).toContainText(champion)
})
