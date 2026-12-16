/**
 * commit.mjs — Bump the build number, commit, and push to GitHub.
 *
 * For a closing or release preparation, list every intended path after `--`:
 *   node tools/commit.mjs "docs: update the handover" -- STATUS.md
 *
 * What it does:
 *   1. Bumps the build number in version.json
 *   2. Stages the named files and version.json. With no path list, keeps the legacy whole-tree flow.
 *   3. Commits with the provided message + version stamp
 *   4. Pushes to origin/main
 *
 * Commit message format: "<your message> [0.1 (5)]"
 *
 * Related: version.mjs (version management), release.mjs (full releases)
 */

import { execFileSync } from 'child_process'
import { resolve, dirname } from 'path'
import { fileURLToPath } from 'url'
import { bumpBuild, formatVersion } from './version.mjs'
import { prepareCommitPaths, stageAndInspect } from './stage.mjs'

const __dirname = dirname(fileURLToPath(import.meta.url))
const ROOT = resolve(__dirname, '..')

const args = process.argv.slice(2)
if (args.length === 0) {
  console.error('\n❌ Provide a commit message: node tools/commit.mjs "your message"\n')
  process.exit(1)
}

const separator = args.indexOf('--')
const userMessage = (separator < 0 ? args : args.slice(0, separator)).join(' ')
const selectedPaths = separator < 0 ? null : args.slice(separator + 1)

try {
  if (!userMessage.trim() || selectedPaths?.length === 0) {
    throw new Error('Provide a commit message and name files after -- when using explicit staging.')
  }
  const files = selectedPaths && prepareCommitPaths(ROOT, [...selectedPaths, 'version.json'])
  const vStr = formatVersion(bumpBuild())
  const fullMessage = `${userMessage} [${vStr}]`

  console.log(`\n📦 Committing: ${fullMessage}\n`)
  if (files) stageAndInspect(ROOT, files)
  else execFileSync('git', ['add', '-A'], { cwd: ROOT, stdio: 'inherit' })
  execFileSync('git', ['commit', '-m', fullMessage], { cwd: ROOT, stdio: 'inherit' })
  execFileSync('git', ['push'], { cwd: ROOT, stdio: 'inherit' })
  console.log(`\n✅ Pushed to GitHub: ${vStr}\n`)
} catch (error) {
  console.error('\n❌ Commit or push failed:', error.message)
  process.exit(1)
}
