#!/usr/bin/env node
// [NOT-TESTED: work-area read and documentation gates, origin #214]
import { createHash, randomBytes } from 'node:crypto';
import { appendFileSync, existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const marker = '.kaif/kaif.json';
const script = '.kaif/hooks/work-area-knowledge.mjs';
const stateDir = '.kaif/work-area-knowledge';
const areaName = /^[a-z][a-z0-9_-]*$/;
const codexId = /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i;
const readChunkLength = 3000;
const digest = value => createHash('sha256').update(value).digest('hex');
const isRecord = value => value && typeof value === 'object' && !Array.isArray(value);
const readConfig = root => JSON.parse(readFileSync(join(root, marker), 'utf8').replace(/^\uFEFF/, ''));
const isInside = (root, path) => {
  const rel = relative(root, path);
  return rel && rel !== '..' && !rel.startsWith('..' + sep) && !isAbsolute(rel);
};

function projectRoot(cwd) {
  for (let dir = resolve(cwd); ; dir = dirname(dir)) {
    if (existsSync(join(dir, marker))) return dir;
    if (dir === dirname(dir)) return null;
  }
}

function loadAreas(root, config, onInvalid = error => { throw error; }) {
  const registry = config.workAreas ?? {};
  if (!isRecord(registry)) throw new Error('workAreas must be an object');
  const areas = new Map();
  for (const [id, entry] of Object.entries(registry)) {
    try {
      if (!areaName.test(id) || !isRecord(entry) || typeof entry.notes !== 'string' || isAbsolute(entry.notes) ||
          !isInside(root, resolve(root, entry.notes)) || !Array.isArray(entry.operations) || !entry.operations.length)
        throw new Error('expected a project-relative notes path and at least one operation');
      const operations = entry.operations.map(operation => {
        if (!isRecord(operation) || typeof operation.tool !== 'string' || !operation.tool.trim() ||
            (operation.input !== undefined && typeof operation.input !== 'string'))
          throw new Error('expected a tool name and an optional input regex');
        if (['Bash', 'PowerShell'].includes(operation.tool) && !operation.input?.trim())
          throw new Error('shell operations require an input regex for the actual command');
        return { tool: operation.tool, input: operation.input === undefined ? null : new RegExp(operation.input, 'u') };
      });
      areas.set(id, { notes: entry.notes, operations });
    } catch (error) { onInvalid(new Error(`Invalid work area ${id}: ${error.message}`)); }
  }
  return areas;
}

function notesOf(root, area) {
  const path = resolve(root, area.notes);
  if (!existsSync(path)) throw new Error(`Create the work area's notes at ${area.notes}`);
  if (!isInside(realpathSync(root), realpathSync(path))) throw new Error(`Notes path leaves the project: ${area.notes}`);
  const content = readFileSync(path, 'utf8');
  if (!content.trim()) throw new Error(`Fill the work area's notes at ${area.notes}`);
  return { content, hash: digest(area.notes + '\0' + content) };
}

const parentSession = session => session.split(':', 1)[0];
const sessionFolder = (root, session) => join(root, stateDir, digest(parentSession(session)));
const handoffFolder = root => join(root, stateDir, 'handoffs');
const handoffRecord = (root, session) => join(handoffFolder(root), digest(parentSession(session)) + '.json');

function readSession(file) {
  const entries = new Map();
  let session, deferred = false;
  if (existsSync(file)) for (const line of readFileSync(file, 'utf8').trimEnd().split('\n')) {
    if (!line) continue;
    const event = JSON.parse(line);
    session = event.session;
    if (event.kind === 'defer' || event.kind === 'resume') { deferred = event.kind === 'defer'; continue; }
    if (event.kind === 'reset') {
      for (const state of entries.values()) { delete state.read; delete state.progress; }
      continue;
    }
    const state = entries.get(event.area) || {};
    if (event.kind === 'reading') { delete state.read; state.progress = event; }
    if (event.kind === 'read') { state.read = event.hash; delete state.progress; }
    if (event.kind === 'checked') (state.checked ??= new Map()).set(event.toolId, event.notes);
    if (event.kind === 'work') state.pending ??= { notes: event.notes };
    if (event.kind === 'found') state.pending = {
      notes: state.pending?.notes ?? event.notes,
      base: state.pending?.base ?? event.hash,
      before: state.pending?.before ?? event.before,
      findings: [...new Set([...(state.pending?.findings || []), event.text])],
    };
    if (event.kind === 'done') delete state.pending;
    entries.set(event.area, state);
  }
  return { entries, session, deferred };
}

function sessionState(root, session) {
  if (!session) throw new Error('The hook session ID is required. Use the --session value shown by the gate.');
  const folder = sessionFolder(root, session);
  const file = join(folder, digest(session) + '.jsonl');
  return { ...readSession(file), session, write(event) {
    mkdirSync(folder, { recursive: true });
    appendFileSync(file, JSON.stringify({ ...event, session }) + '\n', 'utf8');
  } };
}

const reportedSession = event => event.agent_id ? `${event.session_id}:${event.agent_id}` : event.session_id;

function pendingAreas(areas, state) {
  return [...areas].flatMap(([id, area]) => {
    const pending = state.entries.get(id)?.pending;
    return pending ? [{ id, area: { ...area, notes: pending.notes || area.notes }, pending, session: state.session }] : [];
  });
}

function pendingForSession(root, areas, session) {
  if (!session || session.includes(':')) return pendingAreas(areas, sessionState(root, session));
  const folder = sessionFolder(root, session);
  if (!existsSync(folder)) return [];
  return readdirSync(folder).filter(name => /^[\da-f]{64}\.jsonl$/.test(name))
    .flatMap(name => pendingAreas(areas, readSession(join(folder, name))));
}

function inheritedKnowledge(root, areas, session) {
  const folder = handoffFolder(root);
  if (!existsSync(folder)) return [];
  return readdirSync(folder).filter(file => /^[\da-f]{64}\.json$/.test(file)).flatMap(file => {
    const owner = JSON.parse(readFileSync(join(folder, file), 'utf8').replace(/^\uFEFF/, ''));
    if (typeof owner !== 'string' || owner === parentSession(session)) return [];
    return pendingForSession(root, areas, owner);
  });
}

const allPendingKnowledge = (root, areas, session) => [...pendingForSession(root, areas, session), ...inheritedKnowledge(root, areas, session)];
const pendingLine = ({ id, area, pending, session }) =>
  `${id} → ${area.notes} · ${pending.findings?.join(' | ') || 'knowledge check pending'} · session ${encodeURIComponent(session)}`;

export function pendingKnowledge(root, session) {
  if (!session || !existsSync(join(root, marker))) return [];
  const config = readConfig(root);
  if (config.hooks === 'off' || !config.workAreas || !Object.keys(config.workAreas).length) return [];
  return pendingForSession(root, loadAreas(root, config, () => {}), session);
}

export function knowledgeDeferred(root, session) {
  return Boolean(session && sessionState(root, session).deferred);
}

export function deferKnowledge(root, session) {
  const pending = pendingKnowledge(root, session);
  if (!pending.length) return;
  const status = readFileSync(join(root, 'STATUS.md'), 'utf8');
  if (!pending.every(entry => status.includes(pendingLine(entry))))
    throw new Error('Record each entry from work-area-knowledge.mjs pending in STATUS.md before force closure');
  if (pending.some(item => parentSession(item.session) === parentSession(session))) {
    mkdirSync(handoffFolder(root), { recursive: true });
    const file = handoffRecord(root, session);
    const temporary = `${file}.${process.pid}.tmp`;
    try {
      writeFileSync(temporary, JSON.stringify(parentSession(session)));
      renameSync(temporary, file);
    } finally { rmSync(temporary, { force: true }); }
  }
  sessionState(root, session).write({ kind: 'defer' });
}

function matchingAreas(areas, event) {
  const input = event.tool_input || {};
  const shell = ['Bash', 'PowerShell'].includes(event.tool_name) && typeof input.command === 'string';
  const body = shell ? input.command : JSON.stringify(input);
  const normalPaths = shell ? body.replaceAll('\\', '/') :
    JSON.stringify(input, (_, value) => typeof value === 'string' ? value.replaceAll('\\', '/') : value);
  // The documented reader and close commands must remain callable from the guarded shell.
  if (shell && /^\s*node\s+(?:"[^"\r\n]+\/work-area-knowledge\.mjs"|\.kaif\/hooks\/work-area-knowledge\.mjs)\s+(?:list|pending|defer|read|found|record|repeat)(?:\s+(?:"[^"\r\n]*"|'[^'\r\n]*'|[^"'\s;&|]+))*\s*$/u.test(body)) return [];
  if (shell && /^\s*node\s+(?:"[^"\r\n]+\/codex-context\.mjs"|(?:\.kaif|framework)\/hooks\/codex-context\.mjs)\s+(?:--begin-handoff|--handoff(?:\s+--defer-knowledge)?|--measure(?:-force)?|--refresh-due|--loop-off)\s*$/u.test(body)) return [];
  if (shell && /^\s*node\s+(?:"[^"\r\n]+\/test-after-code\.mjs"|(?:\.kaif|framework)\/hooks\/test-after-code\.mjs)\s+--status\s*$/u.test(body)) return [];
  const toolNames = event.tool_name === 'apply_patch' ? ['apply_patch', 'Edit', 'Write'] : [event.tool_name];
  return [...areas].filter(([, area]) => area.operations.some(op => toolNames.includes(op.tool) &&
    (!op.input || op.input.test(body) || (normalPaths !== body && op.input.test(normalPaths)))));
}

export function registeredOperation(root, event) {
  if (!event.session_id || !event.tool_use_id || !existsSync(join(root, marker))) return false;
  const config = readConfig(root);
  if (config.hooks === 'off') return false;
  const areas = loadAreas(root, config, () => {});
  const state = sessionState(root, reportedSession(event));
  return matchingAreas(areas, event).some(([id, area]) => state.entries.get(id)?.checked?.get(event.tool_use_id) === area.notes);
}

function documentationEdit(root, areas, event, session) {
  const tool = event.tool_name;
  const input = event.tool_input || {};
  let edited;
  if (tool === 'apply_patch' && typeof input.command === 'string') {
    if (/^\*\*\* (?:Delete File|Move to):/m.test(input.command)) return false;
    edited = [...input.command.matchAll(/^\*\*\* (?:Add|Update) File: (.+)$/gm)].map(match => match[1].trim());
  } else if (['Edit', 'Write', 'MultiEdit'].includes(tool) && typeof input.file_path === 'string') edited = [input.file_path];
  else return false;
  const documents = [...areas.values()].map(area => resolve(root, area.notes));
  for (const { area } of allPendingKnowledge(root, areas, session)) documents.push(resolve(root, area.notes));
  documents.push(resolve(root, 'STATUS.md'), resolve(root, 'FAREWELL_MESSAGE_FROM_THE_PREVIOUS_CHAT.md'));
  return edited.length > 0 && edited.every(path => documents.some(doc => relative(doc, resolve(event.cwd || root, path)) === ''));
}

function runCommand(root, areas, args) {
  const [action, id, flag, value, ...words] = args;
  if (action === 'list') {
    for (const [name, area] of areas) {
      const when = area.operations.map(op => op.input ? `${op.tool} ${op.input}` : op.tool).join(', ');
      console.log(`${name} → ${area.notes} · read before ${when}`);
    }
    return;
  }
  if (action === 'pending') {
    if (!areas.size) return;
    const session = id === '--session' ? decodeURIComponent(flag || '') : process.env.CODEX_THREAD_ID || process.env.CLAUDE_CODE_SESSION_ID;
    const pending = args.includes('--current') ? pendingForSession(root, areas, session) : allPendingKnowledge(root, areas, session);
    for (const entry of pending) console.log(pendingLine(entry));
    if (pending.length) process.exitCode = 1;
    return;
  }
  if (action === 'defer') {
    const session = id === '--session' ? decodeURIComponent(flag || '') : process.env.CODEX_THREAD_ID || process.env.CLAUDE_CODE_SESSION_ID;
    if (areas.size && !session) throw new Error('Use the --session value shown by the work-area gate');
    deferKnowledge(root, session);
    return;
  }
  const area = areas.get(id);
  if (!area || !['read', 'found', 'record', 'repeat'].includes(action))
    throw new Error('Usage: work-area-knowledge.mjs list | <read|found|record|repeat> <area> [--session <id>] [description or evidence]');
  const session = flag === '--session' ? decodeURIComponent(value || '') : process.env.CODEX_THREAD_ID || process.env.CLAUDE_CODE_SESSION_ID;
  const text = (flag === '--session' ? words : args.slice(2)).join(' ').trim();
  const state = sessionState(root, session);
  const active = state.entries.get(id);
  const pendingNotes = active?.pending?.notes;
  const target = action === 'record' || action === 'repeat' ? { ...area, notes: pendingNotes || area.notes } : area;
  const notes = notesOf(root, target);
  if (action === 'read') {
    const characters = [...notes.content];
    const progress = active?.progress;
    if (text && (progress?.token !== text || progress.hash !== notes.hash))
      throw new Error(`Start reading ${area.notes} again without a continuation token`);
    const offset = text ? progress.offset : 0;
    if (text && offset === characters.length) {
      state.write({ kind: 'read', area: id, hash: notes.hash });
      console.log(`Recorded the complete read of ${area.notes}.`);
      return;
    }
    const chunk = characters.slice(offset, offset + readChunkLength).join('');
    process.stdout.write(chunk + (chunk.endsWith('\n') ? '' : '\n'));
    if (characters.length > readChunkLength) {
      const next = Math.min(offset + readChunkLength, characters.length);
      const token = randomBytes(9).toString('hex');
      state.write({ kind: 'reading', area: id, hash: notes.hash, offset: next, token });
      console.log(`${next === characters.length ? 'Confirm' : 'Continue'} reading: node "${join(root, script).split(sep).join('/')}" read ${id} --session "${encodeURIComponent(session)}" ${token}`);
    } else state.write({ kind: 'read', area: id, hash: notes.hash });
    return;
  }
  if (!text) throw new Error(`${action} requires a description, evidence reference or reason`);
  if (action === 'found') {
    if (pendingNotes && pendingNotes !== area.notes) throw new Error(`Close the work-area check for ${pendingNotes} first`);
    if (active?.read !== notes.hash) throw new Error(`Read ${area.notes} in the current session first`);
    if (notes.content.includes(text)) throw new Error(`That wording is already in ${area.notes}. Describe the new fact or record a reasoned repeat.`);
    state.write({ kind: 'found', area: id, notes: area.notes, hash: notes.hash, text, ...(active.pending?.before === undefined ? { before: notes.content } : {}) });
    console.log(`Record this finding in ${area.notes} with its evidence, then run record for ${id}.`);
    return;
  }
  if (!active?.pending) throw new Error(`${id} has no outstanding knowledge check in this session`);
  const findings = active.pending.findings || [];
  if (action === 'repeat' && findings.length) throw new Error(`Document the declared findings in ${target.notes} before completion`);
  if (action === 'record' && (!findings.length || notes.hash === active.pending.base ||
      !findings.every(fact => notes.content.includes(fact)) ||
      notes.content.split(text).length <= (active.pending.before || '').split(text).length))
    throw new Error(`Declare new facts with found, then add them and their evidence reference to ${target.notes}`);
  state.write({ kind: 'done', area: id, action, hash: notes.hash, text });
  if (existsSync(handoffRecord(root, session)) && !pendingForSession(root, areas, parentSession(session)).length)
    rmSync(handoffRecord(root, session), { force: true });
  console.log(`Knowledge check closed for ${id}.`);
}

async function hookOutput(root, areas, event) {
  if (!areas.size || !event.session_id) return null;
  const session = reportedSession(event);
  const state = sessionState(root, session);
  const phase = event.hook_event_name;
  if (phase === 'UserPromptSubmit') {
    if (state.deferred && !/^\s*<(?:task-notification|system-reminder|agent-message)\b/i.test(String(event.prompt || '')))
      state.write({ kind: 'resume' });
    return null;
  }
  if (phase === 'SessionStart' || phase === 'PostCompact') {
    if (phase === 'PostCompact' || ['compact', 'clear'].includes(event.source)) state.write({ kind: 'reset' });
    return null;
  }
  const command = (action, area, owner = session) => `node "${join(root, script).split(sep).join('/')}" ${action} ${area} --session "${encodeURIComponent(owner)}"`;
  const closeHint = (id, area, pending, owner = session) => {
    const record = `Update ${area.notes} and run ${command('record', id, owner)} "<evidence reference>".`;
    if (pending.findings?.length) return `${id}: ${pending.findings.join(' | ')} — ${record}`;
    return `${id}: For a new fact run ${command('found', id, owner)} "<fact>", then update ${area.notes} and record the evidence. For a repeat run ${command('repeat', id, owner)} "<reason>".`;
  };
  if (phase === 'Stop' || phase === 'SubagentStop') {
    if (phase === 'Stop' && existsSync(new URL('./codex-window-state.mjs', import.meta.url))) {
      const { skipCodexStopGuard } = await import('./codex-window-state.mjs');
      if (await skipCodexStopGuard(root, event)) return null;
    }
    if (codexId.test(session)) {
      const runtime = join(root, '.kaif', 'codex-runtime', session);
      const paused = join(runtime, 'paused');
      if (existsSync(paused) && readFileSync(paused, 'utf8').trim() === 'owner-stop') return null;
    }
    if (state.deferred) return null;
    const outstanding = phase === 'SubagentStop' ? pendingAreas(areas, state) : pendingForSession(root, areas, session);
    const debt = outstanding.map(({ id, area, pending, session: owner }) => closeHint(id, area, pending, owner));
    return debt.length ? { decision: 'block', reason: `Close the work-area knowledge check before handing back work. ${debt.join('\n')}` } : null;
  }
  if (phase !== 'PreToolUse' && phase !== 'PostToolUse') return null;
  const matching = matchingAreas(areas, event);
  const registerCheck = () => {
    if (phase === 'PreToolUse' && event.tool_use_id) for (const [id, area] of matching)
      state.write({ kind: 'checked', area: id, toolId: event.tool_use_id, notes: area.notes });
  };
  if (documentationEdit(root, areas, event, session)) { registerCheck(); return null; }
  const commandInput = event.tool_input?.command;
  const runtime = join(root, '.kaif', 'codex-runtime', session);
  const handingOver = state.deferred || (codexId.test(session) && existsSync(join(runtime, 'handover-start.json')) && !existsSync(join(runtime, 'handoff')));
  if (handingOver &&
      ['Bash', 'PowerShell'].includes(event.tool_name) && typeof commandInput === 'string' &&
      /^\s*(?:git\s+(?:status|diff|log|add|commit|push)(?:\s+[^\r\n;&|]*)?|node\s+tools\/commit\.mjs\s+[^\r\n;&|]+)\s*$/u.test(commandInput)) return null;
  if (phase === 'PreToolUse' && matching.length && state.deferred) state.write({ kind: 'resume' });
  const inherited = phase === 'PreToolUse' && matching.length ? inheritedKnowledge(root, areas, session) : [];
  for (const [id, area] of matching) {
    const active = state.entries.get(id);
    if (phase === 'PostToolUse') {
      if (!active?.pending) state.write({ kind: 'work', area: id, notes: active?.checked?.get(event.tool_use_id) || area.notes });
      continue;
    }
    let reason;
    const carried = inherited.find(item => item.id === id);
    if (carried) reason = closeHint(id, area, carried.pending, carried.session);
    else if (active?.pending && (active.pending.findings?.length || active.pending.notes !== area.notes))
      reason = closeHint(id, { ...area, notes: active.pending.notes || area.notes }, active.pending);
    else {
      let notes;
      try { notes = notesOf(root, area); } catch (error) { reason = `${error.message}. Then run ${command('read', id)}.`; }
      if (notes && active?.read !== notes.hash) reason = `Read the current notes for ${id} before using ${event.tool_name}: ${command('read', id)}`;
    }
    if (reason) return { hookSpecificOutput: { hookEventName: 'PreToolUse', permissionDecision: 'deny', permissionDecisionReason: reason } };
  }
  registerCheck();
  return null;
}

async function main(args, launcherRoot) {
  try {
    const event = args.length ? null : JSON.parse(readFileSync(0, 'utf8').replace(/^\uFEFF/, ''));
    const installedRoot = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
    const root = launcherRoot || (process.env.CLAUDE_PROJECT_DIR && projectRoot(process.env.CLAUDE_PROJECT_DIR)) ||
      (existsSync(join(installedRoot, marker)) && installedRoot) || projectRoot(process.cwd()) || (event?.cwd && projectRoot(event.cwd));
    if (!root && args.length) throw new Error('No KAIF project marker found in the working directory');
    if (root) {
      const config = readConfig(root);
      if (args.length) runCommand(root, args[0] === 'list' ? loadAreas(root, config) : loadAreas(root, config, () => {}), args);
      else if (config.hooks !== 'off') {
        const errors = [];
        const areas = loadAreas(root, config, error => errors.push(error.message));
        const reply = await hookOutput(root, areas, event);
        if (reply || errors.length) console.log(JSON.stringify({ ...reply, ...(errors.length ? { systemMessage: errors.join('\n') } : {}) }));
      }
    }
  } catch (error) {
    if (args.length) {
      console.error(error.message);
      process.exitCode = 1;
    } else console.log(JSON.stringify({ systemMessage: `KAIF work-area knowledge: ${error.message}` }));
  }
}

export const runHook = root => main([], root);
if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) await main(process.argv.slice(2));
