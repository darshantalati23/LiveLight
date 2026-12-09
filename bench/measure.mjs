// A small, repeatable measurement of the Compose setup through nginx. Not a benchmark:
// one machine, short runs, results only good for comparing one replica with three.
//
//   node bench/measure.mjs http://localhost:18000 > result.json
//
// Workloads:
//   contested    one room, 60 players who all press every question
//   independent  6 rooms with 10 players each, played at the same time
// Measured, per command the host or a player sends:
//   ack          from sending a command to its acknowledgement
//   propagation  from the host's acknowledgement to each other screen showing that version
// Needs Node 22 or newer (built-in WebSocket and fetch).

const base = process.argv[2] ?? 'http://localhost:18000'
const ws = base.replace(/^http/, 'ws')
const origin = { Origin: base }
const QUESTIONS = Number(process.env.QUESTIONS ?? 15)

const now = () => performance.now()
const pct = (xs, p) => (xs.length ? [...xs].sort((a, b) => a - b)[Math.min(xs.length - 1, Math.floor((p / 100) * xs.length))] : null)
const summary = (xs) => ({ n: xs.length, p50: round(pct(xs, 50)), p95: round(pct(xs, 95)), p99: round(pct(xs, 99)), max: round(Math.max(...xs)) })
const round = (x) => (x == null ? null : Math.round(x * 10) / 10)

async function post(path, body, cookie) {
  const r = await fetch(`${base}/api/v1${path}`, { method: 'POST', headers: { ...origin, 'Content-Type': 'application/json', ...(cookie ? { Cookie: cookie } : {}) }, body: JSON.stringify(body) })
  const setCookie = r.headers.get('set-cookie')
  return { status: r.status, body: r.status === 201 ? await r.json() : null, cookie: setCookie ? setCookie.split(';')[0] : cookie }
}

/** One live connection that remembers the newest version and when each arrived. */
function connect(code, role, cookie) {
  return new Promise((resolve, reject) => {
    const socket = new WebSocket(`${ws}/api/v1/rooms/${code}/live?role=${role}`, { headers: { ...origin, ...(cookie ? { Cookie: cookie } : {}) } })
    const c = { socket, version: -1, arrived: new Map(), acks: new Map(), view: null, waiters: [] }
    socket.onmessage = (e) => {
      const m = JSON.parse(e.data)
      if (m.kind === 'event') {
        c.instance = m.instance ?? c.instance
        c.version = Math.max(c.version, m.version)
        if (!c.arrived.has(m.version)) c.arrived.set(m.version, now())
        c.view = m.payload
        c.waiters = c.waiters.filter((w) => !w())
        resolve(c)
      } else if (m.kind === 'ack') c.acks.get(m.commandId)?.(m)
    }
    socket.onerror = () => reject(new Error('socket failed'))
    socket.onclose = () => reject(new Error('socket closed'))
    setTimeout(() => reject(new Error('no snapshot within 5 s')), 5_000)
  })
}

function until(c, test, ms = 15_000) {
  return new Promise((resolve, reject) => {
    if (test()) return resolve()
    const timer = setTimeout(() => reject(new Error('timed out waiting')), ms)
    c.waiters.push(() => (test() ? (clearTimeout(timer), resolve(), true) : false))
  })
}

function send(c, type, attemptId = null, payload = {}) {
  const id = crypto.randomUUID()
  const sent = now()
  return new Promise((resolve) => {
    c.acks.set(id, (m) => resolve({ ...m, ms: now() - sent, at: now() }))
    c.socket.send(JSON.stringify({ v: 1, id, type, room: c.view.game.code, attemptId, payload }))
  })
}

async function room(players, name) {
  const created = await post('/rooms', { name, capacity: 100, lateJoin: true, requireApproval: false, passcode: '', leaderboard: 'live', spectators: true, questionSeconds: 0, answerSeconds: 0, questions: QUESTIONS + 1, scoring: { correct: 10, incorrect: -5, partial: 5 } })
  if (created.status !== 201) throw new Error(`create: ${created.status}`)
  const code = created.body.code
  const host = await connect(code, 'host', created.cookie)
  const phones = []
  for (let i = 0; i < players; i++) {
    const joined = await post(`/rooms/${code}/participants`, { name: `Player ${i}` })
    if (joined.status !== 204) throw new Error(`join: ${joined.status}`)
    const phone = await connect(code, 'participant', joined.cookie)
    phone.cookie = joined.cookie
    phones.push(phone)
  }
  return { code, host, phones }
}

/** Plays questions: open, everyone presses together, judge, next. Collects timings. */
async function play(r, stats) {
  stats.ok += (await send(r.host, 'event.start')).status === 'accepted' ? 1 : 0
  for (let q = 0; q < QUESTIONS; q++) {
    // A host sends a few commands per question. The server allows 40 per connection in 10
    // seconds, so the script waits a little between questions, as a person would.
    await new Promise((r) => setTimeout(r, 800))
    const armed = await send(r.host, 'round.arm', null, { practice: false })
    stats.ack.push(armed.ms)
    if (armed.status !== 'accepted') { stats.errors++; stats.codes[armed.code] = (stats.codes[armed.code] ?? 0) + 1; continue }
    await Promise.all(r.phones.map((p) => until(p, () => p.version >= armed.roomVersion)))
    for (const p of r.phones) stats.propagation.push(p.arrived.get(armed.roomVersion) - armed.at)
    const attempt = r.host.view.game.round.id ?? r.phones[0].view.game.round.id
    const presses = await Promise.all(r.phones.map((p) => send(p, 'buzz', attempt)))
    for (const b of presses) {
      stats.ack.push(b.ms)
      if (b.status === 'accepted') stats.ok++
      else if (!['BEATEN', 'ALREADY_DONE', 'BUZZER_CLOSED'].includes(b.code)) { stats.errors++; stats.codes[b.code] = (stats.codes[b.code] ?? 0) + 1 }
    }
    stats.winners.push(presses.filter((b) => b.status === 'accepted').length)
    await until(r.host, () => r.host.view.game.phase === 'answering')
    const judged = await send(r.host, 'judge', attempt, { result: 'correct' })
    stats.ack.push(judged.ms)
    const next = await send(r.host, 'round.next', attempt)
    stats.ack.push(next.ms)
  }
}

async function workload(name, rooms, players) {
  const stats = { ack: [], propagation: [], ok: 0, errors: 0, winners: [], codes: {} }
  const all = await Promise.all(Array.from({ length: rooms }, (_, i) => room(players, `${name} ${i}`)))
  const started = now()
  await Promise.all(all.map((r) => play(r, stats)))
  const seconds = (now() - started) / 1000
  for (const r of all) for (const c of [r.host, ...r.phones]) c.socket.close()
  return {
    workload: name, rooms, playersPerRoom: players, questionsPerRoom: QUESTIONS, seconds: round(seconds),
    pressesAccepted: stats.ok - 1, unexpectedErrors: stats.errors, errorCodes: stats.codes, questionsWithOneWinner: stats.winners.filter((w) => w === 1).length,
    questionsPlayed: stats.winners.length, commandsPerSecond: round(stats.ack.length / seconds),
    ackMs: summary(stats.ack), propagationMs: summary(stats.propagation),
  }
}

// With COMPOSE_PROJECT_NAME set, the database is sampled twice a second: notes waiting in
// the outbox and connections the replicas hold. Through `docker compose exec`, so nothing extra is exposed.
import { execFile } from 'node:child_process'
const sampled = { outboxMax: 0, connectionsMax: 0, samples: 0 }
const sampler = process.env.COMPOSE_PROJECT_NAME && setInterval(() => {
  execFile('docker', ['compose', 'exec', '-T', 'db', 'psql', '-U', 'livelight', '-Atc',
    "SELECT (SELECT count(*) FROM outbox) || ' ' || (SELECT count(*) FROM pg_stat_activity WHERE datname = 'livelight' AND backend_type = 'client backend')"],
  (error, out) => {
    if (error) return
    const [outbox, connections] = out.trim().split(' ').map(Number)
    sampled.samples++
    sampled.outboxMax = Math.max(sampled.outboxMax, outbox)
    sampled.connectionsMax = Math.max(sampled.connectionsMax, connections)
  })
}, 500)

/**
 * Kills the replica holding the first phone's socket (needs LIVELIGHT_DIAGNOSTICS=true and
 * COMPOSE_PROJECT_NAME) and times how long each affected phone takes to have a socket on
 * another replica and its first snapshot there. Phones retry every half second, like the app's first retries.
 */
async function recovery(players) {
  const r = await room(players, 'recovery')
  const victim = r.phones[0].instance
  if (!victim) return { skipped: 'LIVELIGHT_DIAGNOSTICS is off' }
  const affected = r.phones.filter((p) => p.instance === victim)
  const containers = await new Promise((done) => execFile('docker', ['ps', '--format', '{{.ID}} {{.Names}}'], (_, out) => done(out)))
  const container = containers.split(/\r?\n/).find((l) => l.startsWith(victim.slice(0, 12))).split(' ')[1]
  const killed = now()
  const times = await Promise.all(affected.map(async (p) => {
    const cookie = p.cookie
    await new Promise((done) => {
      if (p.socket.readyState === 3) return done()
      p.socket.onclose = done
      setTimeout(done, 30_000)
    })
    for (let tries = 0; tries < 60; tries++) {
      await new Promise((t) => setTimeout(t, 500))
      try {
        const again = await connect(r.code, 'participant', cookie)
        again.socket.close()
        if (again.instance !== victim) return now() - killed
      } catch {
        // Not yet: nginx may still try the dead replica once.
      }
    }
    return null
  }).concat([new Promise((done) => execFile('docker', ['kill', container], () => done(null)))]))
  const recovered = times.filter((t) => t !== null)
  for (const c of [r.host, ...r.phones]) c.socket.close()
  return { workload: 'recovery', playersInRoom: players, phonesOnKilledReplica: recovered.length, recoveryMs: summary(recovered) }
}

const results = []
results.push(await workload('contested', 1, 60))
results.push(await workload('independent', 6, 10))
if (process.env.RECOVERY) results.push(await recovery(30))
if (sampler) clearInterval(sampler)
console.log(JSON.stringify({ results, database: sampled }, null, 2))
// A socket that opened after its connect() had given up would otherwise keep Node running.
process.exit(0)
