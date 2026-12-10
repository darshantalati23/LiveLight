// LiveLight's protocol-aware load and correctness harness. See docs/benchmarking.md.
//
//   node bench/measure.mjs http://localhost:8000                     Phase 4's two workloads, unchanged in meaning
//   WORKLOAD=contention PLAYERS=2,10,25,50,100 MODE=classic node bench/measure.mjs http://localhost:8000
//
// Workloads (WORKLOAD=, comma-separated):
//   standard     contested (1 room x 60) and independent (6 rooms x 10), as in Phase 4
//   contention   one room per size in PLAYERS, everyone presses every question; MODE classic, ranked or rebound
//   independent  ROOMS rooms of PLAYERS players at the same time
//   payload      one player; host and public message sizes and REST snapshot times after 0, 10, 40, 100, 200 questions
//   sustained    ROOMS rooms of PLAYERS players playing for DURATION seconds, reported per minute
//   idle         SOCKETS spectator sockets over rooms of 250, held for HOLD seconds while each room plays
//   reports      contention in one room, without and then with continuous report and download requests
//   recovery     kills the replica holding the first phone (3 replicas, LIVELIGHT_DIAGNOSTICS=true) and times reconnection
//
// Every press is checked, not only timed: one winner per Classic question, unique contiguous Ranked
// positions, a Rebound player who missed refused on the reopened question, and final scores equal to
// what was judged. A run with a correctness failure says so and exits with status 1.
//
// Times are taken on this machine with performance.timeOrigin + performance.now(), the same clock in
// every thread. Phones live in WORKERS worker threads, and each incoming frame is timestamped before it
// is parsed, so a burst of messages is not timed by when this process got round to reading them.
// Needs Node 22 or newer (built-in WebSocket and fetch). RAW=dir writes every sample as CSV.

import { execFile } from 'node:child_process'
import { mkdirSync, writeFileSync } from 'node:fs'
import { availableParallelism } from 'node:os'
import { isMainThread, parentPort, Worker, workerData } from 'node:worker_threads'

const t = () => performance.timeOrigin + performance.now()
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

/** One live connection that notes when each version arrived, before reading it. */
function connect(base, code, role, cookie) {
  return new Promise((resolve, reject) => {
    const socket = new WebSocket(`${base.replace(/^http/, 'ws')}/api/v1/rooms/${code}/live?role=${role}`,
      { headers: { Origin: base, ...(cookie ? { Cookie: cookie } : {}) } })
    const c = { socket, cookie, version: -1, arrived: new Map(), acks: new Map(), view: null, bytes: 0, waiters: [], instance: null }
    socket.onmessage = (e) => {
      const at = t()
      const m = JSON.parse(e.data)
      if (m.kind === 'event') {
        c.instance = m.instance ?? c.instance
        if (!c.arrived.has(m.version)) c.arrived.set(m.version, at)
        if (m.version >= c.version) {
          c.version = m.version
          c.view = m.payload
          c.bytes = Buffer.byteLength(e.data)
        }
        c.waiters = c.waiters.filter((w) => !w())
        resolve(c)
      } else if (m.kind === 'ack') c.acks.get(m.commandId)?.({ ...m, at })
    }
    socket.onerror = () => reject(new Error('socket failed'))
    socket.onclose = () => reject(new Error('socket closed'))
    setTimeout(() => reject(new Error('no snapshot within 10 s')), 10_000)
  })
}

function until(c, test, ms = 20_000) {
  return new Promise((resolve, reject) => {
    if (test()) return resolve()
    const timer = setTimeout(() => reject(new Error(`timed out waiting (${test})`)), ms)
    c.waiters.push(() => (test() ? (clearTimeout(timer), resolve(), true) : false))
  })
}

/** Sends one command and resolves with its acknowledgement and the time it took. */
function send(c, type, attemptId = null, payload = {}) {
  const id = crypto.randomUUID()
  const sent = t()
  return new Promise((resolve) => {
    c.acks.set(id, (m) => resolve({ ...m, sent, ms: m.at - sent }))
    c.socket.send(JSON.stringify({ v: 1, id, type, room: c.view.game.code, attemptId, payload }))
  })
}

/** First arrival of `version` or any later one: notices are coalesced, so a screen may skip a version. */
const arrivalOf = (c, version) => Math.min(...[...c.arrived].filter(([v]) => v >= version).map(([, at]) => at))

// ---------------------------------------------------------------- Phones, in worker threads

if (!isMainThread) {
  const { base } = workerData
  const rooms = new Map()
  parentPort.on('message', async (m) => {
    const reply = (data) => parentPort.postMessage({ id: m.id, ...data })
    try {
      if (m.op === 'connect') {
        const phones = await Promise.all(m.cookies.map((cookie) => connect(base, m.code, m.role, cookie)))
        rooms.set(m.code, [...(rooms.get(m.code) ?? []), ...phones])
        reply({ instances: phones.map((p) => p.instance) })
      } else if (m.op === 'await') {
        const phones = rooms.get(m.code) ?? []
        await Promise.all(phones.map((p) => until(p, () => p.version >= m.version)))
        reply({ arrivals: phones.map((p) => arrivalOf(p, m.version)), bytes: phones[0]?.bytes ?? 0 })
      } else if (m.op === 'buzz') {
        const phones = (rooms.get(m.code) ?? []).filter((p) => p.view?.me)
        const results = await Promise.all(phones.map((p) => send(p, 'buzz', m.attemptId).then((a) => ({ me: p.view.me.id, ms: a.ms, status: a.status, code: a.code }))))
        reply({ results })
      } else if (m.op === 'close') {
        for (const phones of rooms.values()) for (const p of phones) p.socket.close()
        rooms.clear()
        reply({})
      }
    } catch (e) {
      reply({ error: String(e) })
    }
  })
} else {
  await main()
}

// ---------------------------------------------------------------- Main thread

async function main() {
  const base = process.argv[2] ?? 'http://localhost:8000'
  const env = process.env
  const WORKERS = Number(env.WORKERS ?? Math.max(2, Math.min(4, Math.floor(availableParallelism() / 3))))
  const workers = Array.from({ length: WORKERS }, () => new Worker(new URL(import.meta.url), { workerData: { base } }))
  let next = 0
  const pending = new Map()
  for (const w of workers) w.on('message', (m) => { pending.get(m.id)?.(m); pending.delete(m.id) })
  const ask = (w, msg) => new Promise((resolve, reject) => {
    const id = next++
    pending.set(id, (m) => (m.error ? reject(new Error(m.error)) : resolve(m)))
    w.postMessage({ ...msg, id })
  })
  const everyWorker = (msg) => Promise.all(workers.map((w) => ask(w, msg)))

  const round1 = (x) => (x == null || !Number.isFinite(x) ? null : Math.round(x * 10) / 10)
  const pct = (xs, p) => (xs.length ? [...xs].sort((a, b) => a - b)[Math.min(xs.length - 1, Math.ceil((p / 100) * xs.length) - 1)] : null)
  /** Nearest-rank percentiles over raw samples, with the sample count. */
  const summary = (xs) => ({ n: xs.length, p50: round1(pct(xs, 50)), p95: round1(pct(xs, 95)), p99: round1(pct(xs, 99)), max: round1(xs.length ? Math.max(...xs) : null) })
  const raw = []

  async function post(path, body, cookie) {
    const r = await fetch(`${base}/api/v1${path}`, { method: 'POST', headers: { Origin: base, 'Content-Type': 'application/json', ...(cookie ? { Cookie: cookie } : {}) }, body: JSON.stringify(body) })
    const setCookie = r.headers.get('set-cookie')
    return { status: r.status, body: r.status === 201 ? await r.json() : null, cookie: setCookie ? setCookie.split(';')[0] : cookie }
  }

  /** Keeps a host under the server's 40 commands in 10 seconds per connection, as a person would be. */
  function paced(host) {
    const times = []
    return async (type, attemptId, payload) => {
      while (times.length >= 36 && t() - times[0] < 10_000) await sleep(10_000 - (t() - times[0]) + 20)
      while (times.length && t() - times[0] >= 10_000) times.shift()
      times.push(t())
      return send(host, type, attemptId, payload)
    }
  }

  let roomsMade = 0
  /** A room with its host connected and `players` phones spread over the workers. */
  async function room(players, name, mode = 'classic', extra = {}) {
    // Room creation is limited to 30 a minute per address.
    if (++roomsMade % 25 === 0) await sleep(61_000)
    const created = await post('/rooms', { name, capacity: 500, lateJoin: true, requireApproval: false, passcode: '', leaderboard: 'live', spectators: true,
      questionSeconds: 0, answerSeconds: 0, questions: 100, scoring: { correct: 10, incorrect: -5, partial: 5 },
      ...(mode !== 'classic' && { stages: [{ name: 'Main', mode, teamPolicy: 'any', questions: 100, scoring: { correct: 10, incorrect: -5, partial: 5 }, captureMs: 300, qualifyCount: 0 }] }),
      ...extra })
    if (created.status !== 201) throw new Error(`create: ${created.status}`)
    const code = created.body.code
    const host = await connect(base, code, 'host', created.cookie)
    const cookies = []
    for (let i = 0; i < players; i++) {
      const joined = await post(`/rooms/${code}/participants`, { name: `Player ${i}` })
      if (joined.status !== 204) throw new Error(`join: ${joined.status}`)
      cookies.push(joined.cookie)
    }
    const byWorker = workers.map((_, w) => cookies.filter((__, i) => i % WORKERS === w))
    const instances = (await Promise.all(workers.map((w, i) => ask(w, { op: 'connect', code, role: 'participant', cookies: byWorker[i] })))).flatMap((r) => r.instances)
    return { code, host, cookie: created.cookie, players, instances, act: paced(host) }
  }

  const awaitPhones = async (r, version) => (await everyWorker({ op: 'await', code: r.code, version })).flatMap((x) => x.arrivals)
  const buzzAll = async (r, attemptId) => (await everyWorker({ op: 'buzz', code: r.code, attemptId })).flatMap((x) => x.results)

  function newStats() {
    return { host: {}, buzz: [], buzzWon: [], buzzLost: [], propagation: [], codes: {}, errors: 0, questions: 0, checks: { failed: [] }, committed: 0, expected: {} }
  }
  const hostSample = (s, type, a) => {
    (s.host[type] ??= []).push(a.ms)
    raw.push(['host', type, round1(a.ms), a.status, a.code ?? ''])
    if (a.status !== 'accepted') { s.errors++; s.codes[a.code] = (s.codes[a.code] ?? 0) + 1 }
  }
  const EXPECTED_REFUSALS = ['BEATEN', 'ALREADY_DONE', 'BUZZER_CLOSED', 'NOT_ARMED', 'NOT_ELIGIBLE', 'STALE_ROUND', 'NOT_ALLOWED_NOW']
  function presses(s, results) {
    for (const b of results) {
      s.buzz.push(b.ms)
      ;(b.status === 'accepted' ? s.buzzWon : s.buzzLost).push(b.ms)
      raw.push(['buzz', b.status, round1(b.ms), b.code ?? ''])
      if (b.status !== 'accepted' && !EXPECTED_REFUSALS.includes(b.code)) { s.errors++; s.codes[b.code] = (s.codes[b.code] ?? 0) + 1 }
    }
    return results.filter((b) => b.status === 'accepted')
  }
  const fail = (s, what) => s.checks.failed.length < 20 && s.checks.failed.push(what)
  /** Judges the answer on the host's screen. Only an accepted judgement counts towards the expected scores. */
  async function judge(r, s, attemptId, result, points) {
    // Ranked names the answer being judged, so a late click cannot judge the next person in the queue.
    const judged = await r.act('judge', attemptId, { result, buzzId: r.host.view.game.round.buzz?.id })
    hostSample(s, 'judge', judged)
    const who = r.host.view.game.round.buzz?.participantId
    if (judged.status === 'accepted') { s.expected[who] = (s.expected[who] ?? 0) + points; s.committed++ }
    return judged.status === 'accepted'
  }

  /** One question in `mode`, with every check that mode allows. */
  async function question(r, s, mode) {
    const armed = await r.act('round.arm', null, { practice: false })
    hostSample(s, 'round.arm', armed)
    if (armed.status !== 'accepted') return
    for (const at of await awaitPhones(r, armed.roomVersion)) { s.propagation.push(at - armed.at); raw.push(['propagation', '', round1(at - armed.at)]) }
    await until(r.host, () => r.host.version >= armed.roomVersion)
    const attempt = r.host.view.game.round.id
    let won = presses(s, await buzzAll(r, attempt))
    s.questions++
    if (mode === 'classic' && won.length !== 1) fail(s, `classic question with ${won.length} winners`)
    if (mode === 'ranked') {
      await until(r.host, () => r.host.view.game.phase === 'answering')
      const positions = (r.host.view.queue ?? []).map((b) => b.position)
      const people = new Set((r.host.view.queue ?? []).map((b) => b.contestantId))
      if (positions.length !== won.length || people.size !== won.length || positions.some((p, i) => p !== i + 1)) fail(s, `ranked positions ${positions} for ${won.length} accepted`)
    }
    await until(r.host, () => r.host.view.game.phase === 'answering')
    const first = r.host.view.game.round.buzz?.participantId
    if (mode === 'rebound') {
      // The first to answer is wrong; the question reopens without them.
      if (!await judge(r, s, attempt, 'incorrect', -5)) return
      const reopened = await r.act('round.reopen', attempt)
      hostSample(s, 'round.reopen', reopened)
      await until(r.host, () => r.host.version >= reopened.roomVersion && r.host.view.game.phase === 'armed')
      await awaitPhones(r, reopened.roomVersion)
      const again = r.host.view.game.round.id
      const results = await buzzAll(r, again)
      won = presses(s, results)
      const excluded = results.find((b) => b.me === first)
      if (excluded && excluded.status === 'accepted') fail(s, 'rebound let the player who missed press again')
      if (won.length !== 1) fail(s, `rebound reopening with ${won.length} winners`)
      await until(r.host, () => r.host.view.game.phase === 'answering')
      if (await judge(r, s, again, 'correct', 10)) hostSample(s, 'round.next', await r.act('round.next', again))
      return
    }
    if (await judge(r, s, attempt, 'correct', 10)) hostSample(s, 'round.next', await r.act('round.next', attempt))
  }

  /** The server's final scores must be exactly what was judged. */
  async function checkScores(r, s) {
    await sleep(500)
    const view = r.host.view
    for (const row of view.game.standings ?? []) {
      const want = s.expected[row.participantId] ?? 0
      if (row.score !== want) fail(s, `${row.name} has ${row.score}, judged ${want}`)
    }
  }

  function report(name, s, seconds, extra = {}) {
    return {
      workload: name, ...extra, seconds: round1(seconds), questions: s.questions,
      correct: s.checks.failed.length === 0, failedChecks: s.checks.failed,
      unexpectedErrors: s.errors, errorCodes: s.codes,
      committedJudgementsPerSecond: round1(s.committed / seconds),
      commandsPerSecond: round1((s.buzz.length + Object.values(s.host).flat().length) / seconds),
      buzzAckMs: summary(s.buzz), winningBuzzAckMs: summary(s.buzzWon), losingBuzzAckMs: summary(s.buzzLost),
      hostAckMs: Object.fromEntries(Object.entries(s.host).map(([k, v]) => [k, summary(v)])),
      propagationMs: summary(s.propagation),
    }
  }

  async function closeAll(rooms) {
    for (const r of rooms) r.host.socket.close()
    await everyWorker({ op: 'close' })
  }

  async function play(name, rooms, players, questions, mode = 'classic') {
    const s = newStats()
    const all = []
    for (let i = 0; i < rooms; i++) all.push(await room(players, `${name} ${i}`, mode))
    const started = t()
    await Promise.all(all.map(async (r) => {
      hostSample(s, 'event.start', await r.act('event.start'))
      for (let q = 0; q < questions; q++) await question(r, s, mode)
      await checkScores(r, s)
    }))
    const seconds = (t() - started) / 1000
    await closeAll(all)
    return report(name, s, seconds, { mode, rooms, playersPerRoom: players, questionsPerRoom: questions, instances: [...new Set(all.flatMap((r) => r.instances))].length })
  }

  // ---- Workloads

  async function contention() {
    const out = []
    for (const players of (env.PLAYERS ?? '2,10,25,50,100').split(',').map(Number))
      out.push(await play(`contention-${players}`, 1, players, Number(env.QUESTIONS ?? 10), env.MODE ?? 'classic'))
    return out
  }

  /** Bytes and REST snapshot times of a long event, at the same points for any version of LiveLight. */
  async function payload() {
    const s = newStats()
    const r = await room(1, 'payload')
    const display = await connect(base, r.code, 'spectator')
    const points = (env.ROUNDS ?? '0,10,40,100,200').split(',').map(Number)
    const out = []
    let played = 0
    hostSample(s, 'event.start', await r.act('event.start'))
    for (const point of points) {
      while (played < point) { await question(r, s, 'classic'); played++ }
      await sleep(300)
      await until(r.host, () => r.host.view.game.phase === 'ready')
      // Ten sequential REST snapshots (the server allows 60 a minute): each reads the room, builds the host's view and serialises it.
      await pgStatements()
      const times = []
      let bytes = 0
      for (let i = 0; i < 10; i++) {
        const started = t()
        const response = await fetch(`${base}/api/v1/rooms/${r.code}/snapshot?role=host`, { headers: { Cookie: r.cookie } })
        bytes = (await response.arrayBuffer()).byteLength
        times.push(t() - started)
        if (response.status !== 200) fail(s, `snapshot answered ${response.status}`)
      }
      const stats = await pgStatements()
      out.push({ questions: played, hostSocketBytes: r.host.bytes, publicSocketBytes: display.bytes, hostRestBytes: bytes, restSnapshotMs: summary(times), database: stats })
    }
    await checkScores(r, s)
    display.socket.close()
    await closeAll([r])
    return [{ workload: 'payload', correct: s.checks.failed.length === 0, failedChecks: s.checks.failed, points: out }]
  }

  async function sustained() {
    const seconds = Number(env.DURATION ?? 300)
    const s = newStats()
    const rooms = []
    for (let i = 0; i < Number(env.ROOMS ?? 4); i++) rooms.push(await room(Number(env.PLAYERS ?? 25), `sustained ${i}`))
    const started = t()
    const minutes = []
    let mark = { at: started, buzz: 0, propagation: 0, committed: 0 }
    const ticker = setInterval(() => {
      const now = t()
      minutes.push({ minute: minutes.length + 1, buzzAckMs: summary(s.buzz.slice(mark.buzz)), propagationMs: summary(s.propagation.slice(mark.propagation)),
        judgementsPerSecond: round1((s.committed - mark.committed) / ((now - mark.at) / 1000)), hostSocketBytes: rooms[0].host.bytes })
      mark = { at: now, buzz: s.buzz.length, propagation: s.propagation.length, committed: s.committed }
    }, 60_000)
    await Promise.all(rooms.map(async (r, i) => {
      // A room that stops (a version that slows down until a wait times out) is a failed check, not a lost run.
      try {
        hostSample(s, 'event.start', await r.act('event.start'))
        while (t() - started < seconds * 1000) await question(r, s, 'classic')
        await checkScores(r, s)
      } catch (e) { fail(s, `room ${i} stopped after ${round1((t() - started) / 1000)} s: ${e.message}`) }
    }))
    clearInterval(ticker)
    await closeAll(rooms)
    return [{ ...report('sustained', s, (t() - started) / 1000, { rooms: rooms.length, playersPerRoom: Number(env.PLAYERS ?? 25) }), perMinute: minutes }]
  }

  /** Many open sockets: spectators, each room still playing, timed to the spectators' screens. */
  async function idle() {
    const total = Number(env.SOCKETS ?? 500)
    const perRoom = 250
    const s = newStats()
    const rooms = []
    for (let i = 0; i < Math.ceil(total / perRoom); i++) {
      const r = await room(1, `idle ${i}`)
      const count = Math.min(perRoom, total - i * perRoom)
      // Spectators need no join. Spread over the workers like phones.
      const each = Math.ceil(count / WORKERS)
      await Promise.all(workers.map((w, k) => ask(w, { op: 'connect', code: r.code, role: 'spectator', cookies: Array(Math.max(0, Math.min(each, count - k * each))).fill(null) })))
      rooms.push(r)
    }
    const opened = t()
    const hold = Number(env.HOLD ?? 120) * 1000
    await Promise.all(rooms.map(async (r) => {
      hostSample(s, 'event.start', await r.act('event.start'))
      while (t() - opened < hold) { await question(r, s, 'classic'); await sleep(2_000) }
      await checkScores(r, s)
    }))
    await closeAll(rooms)
    return [report('idle', s, (t() - opened) / 1000, { sockets: total, rooms: rooms.length })]
  }

  /** The same contested room twice: alone, then while its organiser keeps reading reports and downloads. */
  async function reports() {
    const players = Number(env.PLAYERS ?? 50), questions = Number(env.QUESTIONS ?? 10)
    const alone = await play('reports-baseline', 1, players, questions)
    const r = await room(players, 'reports-loaded')
    const s = newStats()
    let stop = false
    const reportTimes = []
    const reader = (async () => {
      // The server allows 30 reports and 30 downloads a minute per organiser.
      while (!stop) {
        for (const path of ['report', 'export/answers.csv']) {
          const started = t()
          const res = await fetch(`${base}/api/v1/rooms/${r.code}/${path}`, { headers: { Cookie: r.cookie } })
          await res.arrayBuffer()
          if (res.ok) reportTimes.push(t() - started)
        }
        await sleep(2_100)
      }
    })()
    const started = t()
    hostSample(s, 'event.start', await r.act('event.start'))
    for (let q = 0; q < questions; q++) await question(r, s, 'classic')
    await checkScores(r, s)
    stop = true
    await reader
    await closeAll([r])
    return [alone, { ...report('reports-loaded', s, (t() - started) / 1000, { playersPerRoom: players }), reportMs: summary(reportTimes) }]
  }

  /** Kills the replica holding the first phone; times each affected phone until it has a fresh snapshot elsewhere. */
  async function recovery() {
    const players = Number(env.PLAYERS ?? 60)
    const r = await room(0, 'recovery')
    const phones = []
    for (let i = 0; i < players; i++) {
      const joined = await post(`/rooms/${r.code}/participants`, { name: `Phone ${i}` })
      phones.push(await connect(base, r.code, 'participant', joined.cookie))
    }
    const victim = phones[0].instance
    if (!victim) return [{ workload: 'recovery', skipped: 'LIVELIGHT_DIAGNOSTICS is off' }]
    const affected = phones.filter((p) => p.instance === victim)
    const containers = await new Promise((done) => execFile('docker', ['ps', '--format', '{{.ID}} {{.Names}}'], (_, out) => done(out)))
    const container = containers.split(/\r?\n/).find((l) => l.startsWith(victim.slice(0, 12))).split(' ')[1]
    const killed = t()
    execFile('docker', ['kill', container], () => {})
    const times = await Promise.all(affected.map(async (p) => {
      await new Promise((done) => { if (p.socket.readyState === 3) return done(); p.socket.onclose = done; setTimeout(done, 30_000) })
      // Reconnects like the app's first retries: every half second, to whichever replica nginx picks.
      for (let tries = 0; tries < 60; tries++) {
        await sleep(500)
        try {
          const again = await connect(base, r.code, 'participant', p.cookie)
          again.socket.close()
          if (again.instance !== victim) return t() - killed
        } catch { /* not yet */ }
      }
      return null
    }))
    for (const p of phones) p.socket.close()
    r.host.socket.close()
    const recovered = times.filter((x) => x !== null)
    return [{ workload: 'recovery', phones: players, onKilledReplica: affected.length, recovered: recovered.length, toFreshSnapshotMs: summary(recovered), killed: container }]
  }

  // ---- Database counters, when the Compose project's PostgreSQL has pg_stat_statements (bench/compose.bench.yaml)

  async function psql(sql) {
    if (!env.COMPOSE_PROJECT_NAME) return null
    return new Promise((done) => execFile('docker', ['compose', 'exec', '-T', 'db', 'psql', '-U', 'livelight', '-d', 'livelight', '-Atc', sql],
      (error, out) => done(error ? null : out.trim())))
  }

  /** Statements, rows and execution time PostgreSQL spent since the last call, background work included. */
  async function pgStatements() {
    await psql('CREATE EXTENSION IF NOT EXISTS pg_stat_statements')
    const out = await psql("SELECT coalesce(sum(calls),0) || ' ' || coalesce(sum(rows),0) || ' ' || round(coalesce(sum(total_exec_time),0)::numeric, 2) FROM pg_stat_statements WHERE query NOT ILIKE '%pg_stat_statements%'")
    await psql('SELECT pg_stat_statements_reset()')
    if (!out) return null
    const [calls, rows, ms] = out.split(' ').map(Number)
    return { statements: calls, rows, executionMs: ms }
  }

  const sampled = { outboxMax: 0, connectionsMax: 0, samples: 0 }
  const sampler = env.COMPOSE_PROJECT_NAME && setInterval(async () => {
    const out = await psql("SELECT (SELECT count(*) FROM outbox) || ' ' || (SELECT count(*) FROM pg_stat_activity WHERE datname = 'livelight' AND backend_type = 'client backend')")
    if (!out) return
    const [outbox, connections] = out.split(' ').map(Number)
    sampled.samples++
    sampled.outboxMax = Math.max(sampled.outboxMax, outbox)
    sampled.connectionsMax = Math.max(sampled.connectionsMax, connections)
  }, 500)

  const workloads = {
    standard: async () => [await play('contested', 1, 60, Number(env.QUESTIONS ?? 15)), await play('independent', 6, 10, Number(env.QUESTIONS ?? 15))],
    contention,
    independent: async () => [await play('independent', Number(env.ROOMS ?? 6), Number(env.PLAYERS ?? 10), Number(env.QUESTIONS ?? 15))],
    payload, sustained, idle, reports, recovery,
  }
  const results = []
  const startedAt = new Date().toISOString()
  await pgStatements()
  for (const name of (env.WORKLOAD ?? 'standard').split(',')) {
    if (!workloads[name]) throw new Error(`no workload ${name}`)
    results.push(...await workloads[name]())
  }
  if (sampler) clearInterval(sampler)
  if (env.RAW) {
    mkdirSync(env.RAW, { recursive: true })
    writeFileSync(`${env.RAW}/samples.csv`, 'kind,detail,ms,status,code\n' + raw.map((r) => r.join(',')).join('\n') + '\n')
  }
  const correct = results.every((r) => r.correct !== false)
  console.log(JSON.stringify({ base, startedAt, workers: WORKERS, node: process.version, correct, results, database: sampled }, null, 2))
  // A socket that opened after its connect() had given up would otherwise keep Node running.
  process.exit(correct ? 0 : 1)
}
