import { spawn } from 'node:child_process'
import type { ChildProcess } from 'node:child_process'
import { createWriteStream, mkdirSync, readFileSync } from 'node:fs'
import { connect } from 'node:net'
import { join } from 'node:path'
import { test as base, expect } from '@playwright/test'

export const SETUP_CODE = 'setup-code-for-browser-tests'

const PORT = 18080
/** The server's private metrics listener. Set apart from the default 9090, which another program may hold. */
const MANAGEMENT_PORT = 18090
const LOG = 'test-results/server.log'

/** Whether anything accepts connections on a local port. */
function listening(port: number) {
  return new Promise<boolean>((resolve) => {
    const socket = connect(port, '127.0.0.1')
    socket.once('connect', () => {
      socket.destroy()
      resolve(true)
    })
    socket.once('error', () => resolve(false))
  })
}

/** The end of the server's log, for a failure message that explains itself (P4-005). */
function tail(lines = 40) {
  try {
    return readFileSync(LOG, 'utf8').split('\n').slice(-lines).join('\n')
  } catch {
    return '(no log)'
  }
}

/** The real server, as a process the test can kill. */
export class Backend {
  private process?: ChildProcess
  private exit?: string

  async start() {
    // A server killed a moment ago may still hold its ports. Starting before they are free made the
    // new process exit at once with status 1, which the Phase 4 audit saw in Firefox (P4-005).
    await expect.poll(async () => (await listening(PORT)) || (await listening(MANAGEMENT_PORT)),
      { message: `ports ${PORT} and ${MANAGEMENT_PORT} are still in use`, timeout: 30_000 }).toBe(false)
    const java = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', 'java') : 'java'
    const jar = process.env.LIVELIGHT_TEST_JAR ?? '../server/target/livelight-server.jar'
    mkdirSync('test-results', { recursive: true })
    const log = createWriteStream(LOG, { flags: 'a' })
    log.write(`\n===== server started ${new Date().toISOString()} =====\n`)
    const started = spawn(java, ['-jar', jar], {
      env: { ...process.env, PORT: String(PORT), LIVELIGHT_MANAGEMENT_PORT: String(MANAGEMENT_PORT), LIVELIGHT_SECURE_COOKIES: 'false',
        LIVELIGHT_REGISTRATION: 'open', LIVELIGHT_ADMIN_SETUP_CODE: SETUP_CODE },
      stdio: ['ignore', 'pipe', 'pipe'],
    })
    this.process = started
    this.exit = undefined
    // stderr included: a JVM that cannot start says why there.
    started.stdout.pipe(log)
    started.stderr.pipe(log)
    started.once('exit', (code, signal) => {
      this.exit = signal ? `killed by ${signal}` : `exited with status ${code}`
    })
    await expect(async () => {
      expect(started.exitCode, `the server stopped (${this.exit}). The end of ${LOG}:\n${tail()}`).toBeNull()
      expect((await fetch(`http://127.0.0.1:${PORT}/actuator/health`)).ok).toBe(true)
    }).toPass({ timeout: 60_000 })
  }

  /** No warning and no clean shutdown, like a crash. */
  async kill() {
    const running = this.process
    if (!running || running.exitCode !== null) return
    const exited = new Promise((resolve) => running.once('exit', resolve))
    running.kill('SIGKILL')
    await exited
  }
}

export const test = base.extend<object, { backend: Backend }>({
  backend: [
    async ({}, use) => {
      const backend = new Backend()
      await backend.start()
      await use(backend)
      await backend.kill()
    },
    { scope: 'worker', auto: true, timeout: 90_000 },
  ],
})
export { expect }
