import { execFileSync } from 'node:child_process'
import { lstatSync } from 'node:fs'
import { relative, resolve, sep } from 'node:path'

function gitPaths(root, args) {
  return execFileSync('git', args, { cwd: root, encoding: 'utf8' }).split('\0').filter(Boolean)
}

function checkStagedPaths(root, files) {
  const staged = gitPaths(root, ['diff', '--cached', '--name-only', '--no-renames', '-z'])
  const unexpected = staged.filter((file) => !files.includes(file))
  if (unexpected.length) {
    throw new Error(`The index contains paths outside this commit: ${unexpected.join(', ')}`)
  }
  return staged
}

export function prepareCommitPaths(root, paths) {
  const files = [...new Set(paths.map((path) => relative(root, resolve(root, path)).split(sep).join('/')))]
  const staged = checkStagedPaths(root, files)
  const tracked = new Set(gitPaths(root, ['ls-files', '-z']))
  const toAdd = []
  for (const file of files) {
    if (!file || file === '..' || file.startsWith('../')) {
      throw new Error('Name individual files inside the repository.')
    }
    const entry = lstatSync(resolve(root, file), { throwIfNoEntry: false })
    if (entry?.isDirectory() || (!entry && !tracked.has(file) && !staged.includes(file))) {
      throw new Error(`Name an individual file: ${file}`)
    }
    if (entry || tracked.has(file)) toAdd.push(file)
  }
  if (toAdd.length) {
    execFileSync('git', ['--literal-pathspecs', 'add', '--dry-run', '--', ...toAdd], { cwd: root })
  }
  return { files, toAdd }
}

export function stageAndInspect(root, { files, toAdd }) {
  if (toAdd.length) {
    execFileSync('git', ['--literal-pathspecs', 'add', '--', ...toAdd], { cwd: root, stdio: 'inherit' })
  }
  checkStagedPaths(root, files)
  execFileSync('git', ['diff', '--cached', '--stat'], { cwd: root, stdio: 'inherit' })
}
