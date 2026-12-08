import { spawn } from 'node:child_process'
import type { ChildProcess } from 'node:child_process'
import { createWriteStream, mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { test as base, expect } from '@playwright/test'

export const SETUP_CODE = 'setup-code-for-browser-tests'

/** The real server, as a process the test can kill. */
export class Backend {
  private process?: ChildProcess

  async start() {
    const java = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', 'java') : 'java'
    const jar = process.env.LIVELIGHT_TEST_JAR ?? '../server/target/livelight-server.jar'
    const started = spawn(java, ['-jar', jar], {
      env: { ...process.env, PORT: '18080', LIVELIGHT_SECURE_COOKIES: 'false', LIVELIGHT_REGISTRATION: 'open', LIVELIGHT_ADMIN_SETUP_CODE: SETUP_CODE },
      stdio: ['ignore', 'pipe', 'pipe'],
    })
    this.process = started
    mkdirSync('test-results', { recursive: true })
    const log = createWriteStream('test-results/server.log', { flags: 'a' })
    started.stdout.pipe(log)
    started.stderr.pipe(log)
    await expect(async () => {
      expect(started.exitCode, 'the server stopped, see test-results/server.log').toBeNull()
      expect((await fetch('http://127.0.0.1:18080/actuator/health')).ok).toBe(true)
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
