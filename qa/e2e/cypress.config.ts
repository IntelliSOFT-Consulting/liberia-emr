import { defineConfig } from 'cypress'
import { execFileSync } from 'child_process'
import { createHmac } from 'crypto'
import fs from 'fs'
import path from 'path'
import { fileURLToPath } from 'url'

const envFilePath = path.resolve(path.dirname(fileURLToPath(import.meta.url)), 'cypress.env.json')
const localEnv = fs.existsSync(envFilePath)
  ? JSON.parse(fs.readFileSync(envFilePath, 'utf8'))
  : {}

const defaultBaseUrl = process.env.CYPRESS_BASE_URL ?? process.env.BASE_URL ?? localEnv.baseUrl ?? 'http://localhost:8080'
const localAllowedHosts = localEnv.CYPRESS_BASE_URL_ALLOWLIST ?? localEnv.baseUrlAllowlist ?? localEnv.allowedBaseUrlHosts
const configuredAllowlist = [process.env.CYPRESS_BASE_URL_ALLOWLIST, process.env.BASE_URL_ALLOWLIST, localAllowedHosts]
  .find((value) => {
    if (Array.isArray(value)) {
      return value.length > 0
    }

    if (typeof value === 'string') {
      return value.trim().length > 0
    }

    return value !== undefined && value !== null
  })

const parseHostAllowlist = (value: unknown): string[] => {
  if (Array.isArray(value)) {
    return value
      .map((entry) => String(entry).trim().toLowerCase())
      .filter(Boolean)
  }

  if (typeof value === 'string') {
    return value
      .split(',')
      .map((entry) => entry.trim().toLowerCase())
      .filter(Boolean)
  }

  return []
}

const assertApprovedBaseUrl = (baseUrl: string, allowlistedHosts: string[]) => {
  let hostname: string

  try {
    hostname = new URL(baseUrl).hostname.toLowerCase()
  } catch {
    throw new Error(
      `[Cypress safety check] Invalid base URL: "${baseUrl}". ` +
      'Set CYPRESS_BASE_URL or BASE_URL to a valid absolute URL.'
    )
  }

  const isLocalhost = hostname === 'localhost' || hostname === '127.0.0.1' || hostname === '::1'
  const isAllowlisted = allowlistedHosts.includes(hostname)

  if (!isLocalhost && !isAllowlisted) {
    const allowlistMessage = allowlistedHosts.length > 0 ? allowlistedHosts.join(', ') : '(empty allowlist)'
    throw new Error(
      `[Cypress safety check] Refusing to run against unapproved host "${hostname}" from base URL "${baseUrl}". ` +
      'Only localhost is allowed by default. For demo/QA, set CYPRESS_BASE_URL_ALLOWLIST (or BASE_URL_ALLOWLIST) to approved hosts. ' +
      `Current allowlist: ${allowlistMessage}.`
    )
  }
}

assertApprovedBaseUrl(defaultBaseUrl, parseHostAllowlist(configuredAllowlist))

// Runs these statements in the database container of the local stack.
const inLocalDatabase = (sql: string): string => {
  const db = execFileSync('docker', ['ps', '-q', '--filter', 'label=com.docker.compose.project=liberiaemr-facility',
    '--filter', 'label=com.docker.compose.service=db'], { encoding: 'utf8' }).trim()
  if (!/^[0-9a-f]+$/.test(db)) {
    throw new Error('Expected one running database container of the liberiaemr-facility stack')
  }
  return execFileSync('docker', ['exec', '-i', db, 'sh', '-c',
    'MYSQL_PWD="$MARIADB_ROOT_PASSWORD" exec mariadb --skip-column-names -uroot "$MARIADB_DATABASE"'],
  { encoding: 'utf8', input: sql })
}

export default defineConfig({
  allowCypressEnv: false,
  env: {
    ...localEnv,
    baseUrl: defaultBaseUrl,
  },
  e2e: {
    baseUrl: defaultBaseUrl,
    viewportWidth: 1440,
    viewportHeight: 900,
    setupNodeEvents(on, config) {
      // AuditLog.cy.ts: the file a download link saved, found by its name's prefix.
      const downloads = () => config.downloadsFolder
      on('task', {
        clearDownloads() {
          fs.rmSync(downloads(), { recursive: true, force: true })
          return null
        },
        // AuditLog.cy.ts: an app build's files by name, source maps left out.
        readDist(dir: string) {
          const files: Record<string, string> = {}
          for (const name of fs.readdirSync(path.resolve(dir))) {
            if (!name.endsWith('.map')) {
              files[name] = fs.readFileSync(path.join(path.resolve(dir), name), 'utf8')
            }
          }
          return files
        },
        // PasswordReset.cy.ts: runs the statements of docs/runbooks/deploy.md that make a reset link, as they
        // are written there, in the database container of the local stack. Yields the token.
        runbookResetToken(systemId: string) {
          const runbook = fs.readFileSync(path.resolve('../../docs/runbooks/deploy.md'), 'utf8')
          const sql = [...runbook.matchAll(/```sql\n([\s\S]*?)```/g)]
            .map(([, block]) => block)
            .find((block) => block.includes('INSERT INTO liberiaemr_password_reset_token'))
          if (!sql?.includes('<system id>') || !/^[\w-]+$/.test(systemId)) {
            throw new Error('docs/runbooks/deploy.md has no statements for a reset link, or the system id is not plain')
          }
          const out = inLocalDatabase(sql.replace('<system id>', systemId))
          const [links, token] = (out.trim().split('\n').pop() ?? '').split('\t')
          if (links !== '1' || !/^[0-9a-f]{64}$/.test(token)) {
            throw new Error(`The runbook made ${links} links`)
          }
          return token
        },
        // PasswordReset.cy.ts: makes the present password of a made-up account this many days old.
        agePassword({ username, days }: { username: string; days: number }) {
          if (!/^e2e-[\w-]+$/.test(username) || !Number.isInteger(days)) {
            throw new Error('Only an account of this run can be made older')
          }
          return Number(inLocalDatabase(`UPDATE liberiaemr_password p JOIN users u ON u.user_id = p.user_id
            SET p.counted_from = NOW() - INTERVAL ${days} DAY WHERE u.username = '${username}';
            SELECT ROW_COUNT();`).trim())
        },
        // SecondStep.cy.ts: what an authenticator app shows (RFC 6238), this many half minutes from now.
        authenticatorCode({ secret, away }: { secret: string; away: number }) {
          const bits = [...secret].map((letter) => 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'.indexOf(letter).toString(2).padStart(5, '0')).join('')
          const key = Buffer.from((bits.match(/.{8}/g) ?? []).map((byte) => parseInt(byte, 2)))
          const moment = Buffer.alloc(8)
          moment.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30_000) + away))
          const hash = createHmac('sha1', key).update(moment).digest()
          const number = hash.readUInt32BE(hash[hash.length - 1] & 15) & 0x7fffffff
          return String(number % 1_000_000).padStart(6, '0')
        },
        // SecondStep.cy.ts: runs the statements of docs/runbooks/second-step.md for a lost phone, as they are written there.
        runbookSecondStep(systemId: string) {
          const runbook = fs.readFileSync(path.resolve('../../docs/runbooks/second-step.md'), 'utf8')
          const sql = [...runbook.matchAll(/```sql\n([\s\S]*?)```/g)]
            .map(([, block]) => block)
            .find((block) => block.includes('DELETE s FROM liberiaemr_second_step'))
          if (!sql?.includes('<system id>') || !/^[\w-]+$/.test(systemId)) {
            throw new Error('docs/runbooks/second-step.md has no statements for a lost phone, or the system id is not plain')
          }
          return Number(inLocalDatabase(sql.replace('<system id>', systemId)).trim())
        },
        readDownload(prefix: string) {
          const dir = downloads()
          const name = fs.existsSync(dir)
            ? fs.readdirSync(dir).find((file) => file.startsWith(prefix) && !file.endsWith('.crdownload'))
            : undefined
          return name ? fs.readFileSync(path.join(dir, name), 'utf8') : null
        },
      })
      return config
    },
  },
})