/**
 * release.mjs — Build a Release Candidate, tag it, and deploy to GitHub Releases.
 *
 * Usage:
 *   node tools/release.mjs               → bumps minor version (0.1 → 0.2)
 *   node tools/release.mjs --major       → bumps major version (0.x → 1.0)
 *   node tools/release.mjs --dry-run     → simulate without building or pushing
 *
 * What it does:
 *   1. Bumps minor (or major) version in version.json
 *   2. Builds release APK via Gradle
 *   3. Renames APK to KrinikCam-vX.Y.apk
 *   4. Commits the version bump and tags the commit (vX.Y)
 *   5. Pushes commit + tag to GitHub
 *   6. Creates GitHub Release via gh CLI with auto-generated release notes
 *
 * Prerequisites: gh CLI installed and authenticated (gh auth login)
 *
 * Related: build.mjs (build only), commit.mjs (commit without release), version.mjs
 */

import { execSync } from 'child_process'
import { existsSync, readFileSync, renameSync, unlinkSync, writeFileSync } from 'fs'
import { resolve, dirname } from 'path'
import { fileURLToPath } from 'url'
import { bumpMinor, bumpMajor, readVersion, formatVersion, formatTag } from './version.mjs'
import { prepareCommitPaths, stageAndInspect } from './stage.mjs'
import './env.mjs' // JAVA_HOME / ANDROID_HOME / adb for gradlew — the shared resolver (2026-10-17)

const __dirname = dirname(fileURLToPath(import.meta.url))
const ROOT = resolve(__dirname, '..')

const args = process.argv.slice(2)
const isMajor = args.includes('--major')
const isDryRun = args.includes('--dry-run')
// --notes-file <path>: hand-written bilingual release notes (EN+RU, the owner's format since 2026-10-17)
// instead of GitHub's auto-generated list. [NOT-TESTED] until the first release that uses it.
const notesIdx = args.indexOf('--notes-file')
const notesFile = notesIdx >= 0 ? resolve(process.cwd(), args[notesIdx + 1] || '') : null
if (notesFile && !existsSync(notesFile)) { console.error(`
❌ --notes-file not found: ${notesFile}
`); process.exit(1) }
const gradlew = process.platform === 'win32' ? 'gradlew.bat' : './gradlew'

// --- Version (compute WITHOUT mutating, so --dry-run has NO side effect) ---
// Bug fix: previously this called bumpMinor()/bumpMajor() (which WRITE version.json) BEFORE the
// dry-run check → a `--dry-run` followed by a real run bumped the minor TWICE and skipped a version
// (e.g. 0.3 → dry-run wrote 0.4 → real run wrote 0.5, v0.4 never released). Now we only PEEK here;
// the real, writing bump happens below only on a real run.
const current = readVersion()
const next = isMajor
  ? { major: current.major + 1, minor: 0, build: 0 }
  : { major: current.major, minor: current.minor + 1, build: 0 }
const vStr = formatVersion(next)
const tag = formatTag(next)

console.log(`\n🚀 KrinikCam — Release ${vStr}  (tag: ${tag})\n`)

if (isDryRun) {
  console.log('🔍 Dry run — skipping build, commit, and GitHub deploy. (version.json NOT modified)')
  console.log(`   Would release: ${vStr}  tag: ${tag}`)
  process.exit(0)
}

// --- Build ---
const gradlewPath = resolve(ROOT, gradlew)
if (!existsSync(gradlewPath)) {
  console.error(`\n❌ Gradle wrapper not found. Run: node tools/setup.mjs first\n`)
  process.exit(1)
}

const versionPath = resolve(ROOT, 'version.json')
const originalVersion = readFileSync(versionPath)
const apkSrc = resolve(ROOT, 'app/build/outputs/apk/release/app-release.apk')
const apkDest = resolve(ROOT, `KrinikCam-${tag}.apk`)
let writtenVersion
let committed = false
let movedApk = false
try {
  const releasePaths = prepareCommitPaths(ROOT, ['version.json'])
  const dirty = execSync('git status --porcelain=v1 --untracked-files=normal', { cwd: ROOT, encoding: 'utf8' })
  if (dirty.trim()) throw new Error(`The release requires a clean working tree:\n${dirty}`)
  if (existsSync(apkDest)) throw new Error(`Release APK already exists: ${apkDest}`)

  if (isMajor) bumpMajor()
  else bumpMinor()
  writtenVersion = readFileSync(versionPath)

  console.log('📦 Building release APK...')
  // absolute quoted path — Windows NoDefaultCurrentDirectoryInExePath (see build.mjs, 2026-10-17)
  execSync(`"${gradlewPath}" assembleRelease`, { cwd: ROOT, stdio: 'inherit' })
  const buildChanges = execSync('git status --porcelain=v1 --untracked-files=normal -- . ":(exclude)version.json"', {
    cwd: ROOT,
    encoding: 'utf8',
  })
  if (buildChanges.trim()) throw new Error(`The working tree changed during the release build:\n${buildChanges}`)
  if (!readFileSync(versionPath).equals(writtenVersion)) throw new Error('version.json changed during the release build.')
  if (!existsSync(apkSrc)) throw new Error(`APK not found at: ${apkSrc}`)
  renameSync(apkSrc, apkDest)
  movedApk = true

  // --- Commit version bump ---
  console.log('\n📝 Committing version bump...')
  stageAndInspect(ROOT, releasePaths)
  execSync(`git commit -m "release: ${vStr}"`, { cwd: ROOT, stdio: 'inherit' })
  committed = true
  execSync(`git tag ${tag}`, { cwd: ROOT, stdio: 'inherit' })
  execSync('git push && git push --tags', { cwd: ROOT, stdio: 'inherit' })

  // --- GitHub Release ---
  console.log('\n📡 Creating GitHub Release...')
  execSync(
    `gh release create ${tag} "${apkDest}" --title "KrinikCam ${tag}" ${notesFile ? `--notes-file "${notesFile}"` : '--generate-notes'}`,
    { cwd: ROOT, stdio: 'inherit' }
  )

  console.log(`\n✅ Released: ${vStr}`)
  console.log(`   → https://github.com/MikalaiKryvusha/KrinikCam/releases/tag/${tag}\n`)
} catch (e) {
  console.error('\n❌ Release failed:', e.message)
  process.exitCode = 1
  if (!committed && writtenVersion && existsSync(versionPath) && readFileSync(versionPath).equals(writtenVersion)) {
    execSync('git restore --staged -- version.json', { cwd: ROOT, stdio: 'inherit' })
    writeFileSync(versionPath, originalVersion)
  }
} finally {
  // Clean up the renamed APK from root after upload
  if (movedApk && existsSync(apkDest)) unlinkSync(apkDest)
}
