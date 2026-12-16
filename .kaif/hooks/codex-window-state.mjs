// Shared Codex window measurements and per-thread boundaries used by the lifecycle hooks.
import { closeSync, createReadStream, existsSync, mkdirSync, openSync, readFileSync, readdirSync, readSync, statSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { homedir } from 'node:os';
import { createInterface } from 'node:readline';

export const WARN = 75, CUT = 80, SOFT = 85, EXPEDITE = 90, FORCE = 95;
const steps = [
  [WARN, 'Window warning. Continue the current work. Automatic canon refresh is now off in this thread.'],
  [CUT, 'Bring the current work to a logical cut.'],
  [SOFT, 'Start $end-chat-soft now.'],
  [EXPEDITE, 'Expedite $end-chat-soft now. Carry any outstanding test debt into the handover.'],
  [FORCE, 'Execute $end-chat-force immediately. Carry any outstanding test debt into the handover.'],
];
export const readJson = p => JSON.parse(readFileSync(p, 'utf8').replace(/^\uFEFF/, ''));
function optionalJson(path) {
  try { return readJson(path); } catch { return {}; }
}
export const runtimeDir = (root, id) => join(root, '.kaif', 'codex-runtime', id);
export const uuid = /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i;
export const contextFailed = dir => existsSync(join(dir, 'context-failure.json'));
export function recordContextFailure(dir, reason) {
  mkdirSync(dir, { recursive: true });
  if (!contextFailed(dir)) writeFileSync(join(dir, 'context-failure.json'), JSON.stringify({ at: new Date().toISOString(), reason }));
}

export function eventThread(root, ev) {
  const id = ev.session_id;
  const envId = process.env.CODEX_THREAD_ID;
  if (!uuid.test(id || '') || ev.agent_id || (envId && envId !== id)) return null;
  const rolloutName = typeof ev.transcript_path === 'string' ? basename(ev.transcript_path) : '';
  return envId === id || existsSync(runtimeDir(root, id)) ||
    (rolloutName.startsWith('rollout-') && rolloutName.endsWith('-' + id + '.jsonl')) ? id : null;
}

export function handoffSaved(root, id, dir) {
  if (existsSync(join(dir, 'handoff')) || existsSync(join(dir, 'closed'))) return true;
  const ids = optionalJson(join(root, '.kaif', 'farewell-capture.json')).closedSessionIds;
  return Array.isArray(ids) && ids.includes(id);
}
export function rootOf(dir) {
  let d = resolve(dir);
  while (!existsSync(join(d, '.kaif', 'kaif.json'))) {
    const up = dirname(d);
    if (up === d) return null;
    d = up;
  }
  return d;
}

function rolloutFor(id) {
  const dirs = [join(process.env.CODEX_HOME || join(homedir(), '.codex'), 'sessions')];
  while (dirs.length) {
    const dir = dirs.pop();
    if (!existsSync(dir)) continue;
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      if (e.isDirectory()) dirs.push(join(dir, e.name));
      else if (e.isFile() && e.name.startsWith('rollout-') && e.name.endsWith('-' + id + '.jsonl')) return join(dir, e.name);
    }
  }
}

export async function measurement(path, id, root, closingAt) {
  if (!path || !existsSync(path)) return {};
  const stream = createReadStream(path);
  const lines = createInterface({ input: stream, crlfDelay: Infinity });
  let meta;
  try { for await (const line of lines) { meta = JSON.parse(line.replace(/^\uFEFF/, '')); break; } }
  finally { lines.close(); stream.destroy(); }
  if (meta?.type !== 'session_meta' || meta.payload?.id !== id || meta.payload.source?.subagent || meta.payload.source === 'subagent')
    throw new Error('Transcript does not identify this main Codex thread.');
  if (typeof meta.payload.cwd === 'string') {
    const recordedRoot = rootOf(meta.payload.cwd);
    if (!recordedRoot || relative(root, recordedRoot)) throw new Error('Codex thread belongs to a different project.');
  }
  // Only complete records from the tail. A large tool result can temporarily hide the latest sample.
  const fd = openSync(path, 'r');
  let rows, end;
  try {
    const size = statSync(path).size, start = Math.max(0, size - 4 * 1024 * 1024);
    const buf = Buffer.alloc(size - start);
    const n = readSync(fd, buf, 0, buf.length, start);
    rows = buf.toString('utf8', 0, n).split('\n');
    end = start + n - Buffer.byteLength(rows.pop()) - 1;
    if (start) rows.shift();
  } finally { closeSync(fd); }
  let sample;
  let sawUsage = false;
  for (const line of rows.reverse()) {
    const recordEnd = end;
    end -= Buffer.byteLength(line) + 1;
    if (sawUsage && (!Number.isSafeInteger(closingAt) || recordEnd <= closingAt)) break;
    const r = JSON.parse(line);
    if (r.type === 'compacted' || (r.type === 'event_msg' && r.payload?.type === 'context_compacted'))
      return { sample, compacted: Number.isSafeInteger(closingAt) && recordEnd > closingAt };
    if (sawUsage || r.type !== 'event_msg' || r.payload?.type !== 'token_count') continue;
    sawUsage = true;
    const info = r.payload.info, used = info?.last_token_usage?.total_tokens, win = info?.model_context_window;
    if (Number.isSafeInteger(used) && used >= 0 && Number.isSafeInteger(win) && win > 0) sample = { used, win, recordEnd };
  }
  return { sample };
}

export function stageOf(sample) {
  return sample && steps.findLast(([p]) => sample.used * 100 >= sample.win * p);
}

export const transcriptOf = (ev, prior, id) =>
  ev.transcript_path || (prior.path && existsSync(prior.path) ? prior.path : rolloutFor(id));

async function observedStage(root, ev, prior, id) {
  try { return stageOf((await measurement(transcriptOf(ev, prior, id), id, root)).sample)?.[0] || 0; }
  catch { return 0; }
}

// Sibling lifecycle commands may run in any order. Check the same transcript when the monitor
// has not delivered the latest stage yet. A session crossing stays recorded even after compaction.
export function markRefreshOff(dir) {
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, 'refresh-off'), '');
}

export async function skipCodexRefresh(root, ev) {
  const id = eventThread(root, ev);
  if (!id) return false;
  const dir = runtimeDir(root, id);
  if (contextFailed(dir) || handoffSaved(root, id, dir) || existsSync(join(dir, 'refresh-off'))) return true;
  const prior = optionalJson(join(dir, 'last-event.json'));
  if (prior.level >= WARN || await observedStage(root, ev, prior, id) >= WARN) {
    markRefreshOff(dir);
    return true;
  }
  return false;
}

export async function skipCodexStopGuard(root, ev) {
  const id = eventThread(root, ev);
  if (!id) return false;
  const dir = runtimeDir(root, id);
  if (contextFailed(dir) || handoffSaved(root, id, dir) || existsSync(join(dir, 'handover-start.json'))) return true;
  const paused = join(dir, 'paused');
  if (existsSync(paused) && readFileSync(paused, 'utf8').trim() === 'owner-stop') return true;
  const prior = optionalJson(join(dir, 'last-event.json'));
  if (prior.closing >= EXPEDITE || prior.level >= EXPEDITE) return true;
  try {
    const { sample, compacted } = await measurement(transcriptOf(ev, prior, id), id, root, prior.sampleAt);
    return compacted || closingStage(prior, stageOf(sample)) >= EXPEDITE;
  } catch { return false; }
}

export function closingStage(prior, stage) {
  const previous = prior.closing || (prior.level >= SOFT ? prior.level : 0);
  return Math.max(previous, stage?.[0] >= SOFT ? stage[0] : 0);
}

const handoverFile = /^(?:STATUS\.md|FAREWELL_MESSAGE_FROM_THE_PREVIOUS_CHAT\.md)$/i;
export function handoverTool(ev, root) {
  const tool = ev.tool_name?.split(/[.:]/).at(-1), input = ev.tool_input || {};
  const isHandoverFile = path => typeof path === 'string' &&
    handoverFile.test(relative(root, resolve(ev.cwd || root, path)));
  if (tool === 'apply_patch') {
    const operations = [...String(input.command || '').matchAll(/^\*\*\* (?:Add File|Update File|Delete File|Move to): (.+)$/gm)];
    return operations.length > 0 && operations.every(m => isHandoverFile(m[1])) &&
      !/^\*\*\* (?:Delete File|Move to):/m.test(input.command);
  }
  if (['Read', 'Write', 'Edit', 'MultiEdit'].includes(tool)) return isHandoverFile(input.file_path || input.path);
  if (!['Bash', 'PowerShell', 'exec_command'].includes(tool)) return false;
  const cmd = String(input.command || '').trim().replaceAll('\\', '/');
  if (!cmd || /[\r\n;&|`$<>]/.test(cmd)) return false;
  if (/^(?:git (?:status|diff|log|add|commit|push|rev-parse)\b|node tools\/commit\.mjs\b|(?:Get-Date|date)\b)/i.test(cmd)) return true;
  if (/^node (?:\.kaif|framework)\/hooks\/(?:codex-context\.mjs\s+--(?:begin-handoff|handoff|measure(?:-force)?|loop-off)|context-window\.mjs\s+--measure|test-after-code\.mjs\s+--status|work-area-knowledge\.mjs\s+(?:pending|defer)\b)/i.test(cmd)) return true;
  return /^(?:Get-Content|cat|rg)\s/i.test(cmd) &&
    /(?:\bSTATUS\.md\b|\bFAREWELL_MESSAGE_FROM_THE_PREVIOUS_CHAT\.md\b|\/end-chat-(?:soft|force)\/SKILL\.md\b)/i.test(cmd);
}
