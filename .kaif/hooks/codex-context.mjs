// Codex hook and manual entry. Codex launches this script directly or imports it with node -e.
// Codex events: UserPromptSubmit, PreToolUse, PostToolUse, PreCompact, Stop, Interrupt.
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { CUT, EXPEDITE, FORCE, SOFT, WARN, closingStage, contextFailed, handoffSaved, handoverTool, markRefreshOff,
  measurement, readJson, recordContextFailure, rootOf, runtimeDir, skipCodexRefresh, stageOf, transcriptOf,
  uuid } from './codex-window-state.mjs';

const compactionStop = 'KAIF context control failed to finish before Codex requested automatic compaction. Open a new chat and resume from STATUS.md.';
const compactedAlready = 'KAIF context control failed: this chat compacted before handover. Open a new chat and resume from the last saved state.';
const loopContinuation = 'Continue the authorized KAIF task from its next executable step. Verify the result. Disarm --loop-off when complete, blocked on the owner, interrupted, or handing over.';

function readOwnerTurn(file) {
  try { return readFileSync(file, 'utf8'); }
  catch (error) {
    if (error.code === 'ENOENT') return null;
    throw error;
  }
}

async function main() {
  const mode = process.argv[2];
  const ev = mode ? {} : JSON.parse(readFileSync(0, 'utf8').replace(/^\uFEFF/, ''));
  const id = ev.session_id || process.env.CODEX_THREAD_ID;
  if (!uuid.test(id || '') || ev.agent_id ||
      (ev.session_id && process.env.CODEX_THREAD_ID && ev.session_id !== process.env.CODEX_THREAD_ID)) return mode ? 2 : 0;
  const root = rootOf(ev.cwd || process.cwd());
  if (!root) return mode ? 2 : 0;
  const dir = runtimeDir(root, id);
  const loop = join(dir, 'autonomous'), seen = join(dir, 'last-event.json');
  const paused = join(dir, 'paused');
  const allowedTurn = join(dir, 'owner-turn');
  const handoverFiles = ['STATUS.md', 'FAREWELL_MESSAGE_FROM_THE_PREVIOUS_CHAT.md'];
  const handoverStart = join(dir, 'handover-start.json');
  const stamp = file => statSync(join(root, file), { bigint: true, throwIfNoEntry: false })?.mtimeNs.toString() ?? null;
  if (mode === '--loop-off' || ev.hook_event_name === 'Interrupt' ||
      (ev.hook_event_name === 'UserPromptSubmit' && /^(?:stop|\u0441\u0442\u043e\u043f|\u043f\u0430\u0443\u0437\u0430|\u043e\u0441\u0442\u0430\u043d\u043e\u0432\u0438\u0441\u044c)(?![\p{L}\p{N}_-])/iu.test(String(ev.prompt || '').trim()))) {
    mkdirSync(dir, { recursive: true });
    if (mode !== '--loop-off') {
      writeFileSync(paused, 'owner-stop\n');
      rmSync(allowedTurn, { force: true });
    } else if (!existsSync(paused)) writeFileSync(paused, 'disarmed\n');
    rmSync(loop, { force: true });
    return 0;
  }
  const prompt = typeof ev.prompt === 'string' ? ev.prompt.trim() : '';
  const ownerPrompt = ev.hook_event_name === 'UserPromptSubmit' && prompt !== '' && prompt !== loopContinuation &&
    !/^(?:<(?:task-notification|system-reminder|agent-message)\b|KAIF Codex:)/i.test(prompt);
  if (ownerPrompt || mode === '--loop-on') rmSync(paused, { force: true });
  if (mode === '--begin-handoff') {
    mkdirSync(dir, { recursive: true });
    rmSync(allowedTurn, { force: true });
    if (!existsSync(handoverStart)) writeFileSync(handoverStart, JSON.stringify(handoverFiles.map(stamp)));
    return 0;
  }
  if (mode === '--handoff') {
    if (!existsSync(handoverStart)) throw new Error('Begin this closure with --begin-handoff before writing STATUS and the farewell.');
    const before = readJson(handoverStart);
    for (const [i, file] of handoverFiles.entries()) {
      if (stamp(file) === before[i] || !readFileSync(join(root, file), 'utf8').trim())
        throw new Error('This closure still needs to save ' + file);
    }
    if (existsSync(new URL('./work-area-knowledge.mjs', import.meta.url))) {
      const { pendingKnowledge, deferKnowledge } = await import('./work-area-knowledge.mjs');
      const pending = pendingKnowledge(root, id);
      if (pending.length) {
        if (!process.argv.includes('--defer-knowledge'))
          throw new Error('Resolve the pending work-area knowledge before handoff. For force closure only, record the pending entries from work-area-knowledge.mjs pending in STATUS.md and use --defer-knowledge.');
        deferKnowledge(root, id);
      }
    }
    mkdirSync(dir, { recursive: true });
    writeFileSync(join(dir, 'handoff'), new Date().toISOString());
    rmSync(loop, { force: true });
    return 0;
  }
  const manualMeasure = mode === '--measure' || mode === '--measure-force';
  if (mode === '--refresh-due') return await skipCodexRefresh(root, { session_id: id }) ? 1 : 0;
  if (readJson(join(root, '.kaif', 'kaif.json')).hooks === 'off' && !manualMeasure) return mode ? 1 : 0;
  if (mode === '--alive') {
    console.log(existsSync(seen) ? 'KAIF Codex hook observed in this thread at ' + readJson(seen).at : 'No KAIF Codex hook observed in this thread. Check project Hooks and trust in Codex.');
    return existsSync(seen) ? 0 : 1;
  }
  if (mode === '--loop-on') { mkdirSync(dir, { recursive: true }); writeFileSync(loop, 'active\n'); return 0; }
  const event = ev.hook_event_name;
  if (event === 'PreCompact') {
    if (ev.trigger !== 'auto') return 0;
    const saved = handoffSaved(root, id, dir);
    console.log(JSON.stringify({ continue: false, stopReason: saved ?
      'KAIF handover is saved. Open a new chat and resume from STATUS.md.' : compactionStop }));
    if (!saved) {
      try { recordContextFailure(dir, 'auto-compaction-requested-before-handover'); }
      catch { /* The veto still applies if the diagnostic cannot be written. */ }
    }
    return 0;
  }
  if (!mode && contextFailed(dir)) {
    if (event === 'Stop') console.log(JSON.stringify({ continue: false, stopReason: compactionStop }));
    else if (event === 'UserPromptSubmit') console.log(JSON.stringify({ decision: 'block', reason: compactionStop }));
    else if (event === 'PreToolUse') console.log(JSON.stringify({ hookSpecificOutput: {
      hookEventName: event, permissionDecision: 'deny', permissionDecisionReason: compactionStop,
    } }));
    return 0;
  }
  if (!mode && handoffSaved(root, id, dir)) {
    if (event === 'Stop') console.log(JSON.stringify({ continue: false, stopReason: 'KAIF handover is saved.' }));
    return 0;
  }
  if (!mode && existsSync(paused) && readFileSync(paused, 'utf8').trim() === 'owner-stop') {
    if (event === 'Stop') console.log(JSON.stringify({ continue: false, stopReason: 'KAIF: stopped by the owner.' }));
    return 0;
  }
  const lock = join(dir, 'lock');
  let acquired = false;
  try {
    if (!mode) {
      if (!['UserPromptSubmit','PreToolUse','PostToolUse','PostCompact','Stop'].includes(event)) return 0;
      mkdirSync(dir, { recursive: true });
      for (let i = 0; i < 80; i++) {
        try { mkdirSync(lock); acquired = true; break; }
        catch (e) {
          if (e.code !== 'EEXIST') throw e;
          try { if (Date.now() - statSync(lock).mtimeMs > 30000) rmSync(lock, { recursive: true, force: true }); } catch {}
          Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 25);
        }
      }
      if (!acquired) return 0;
    }
    const prior = existsSync(seen) ? readJson(seen) : {};
    const path = transcriptOf(ev, prior, id);
    const { sample, compacted } = event === 'PostCompact' ? { compacted: ev.trigger !== 'manual' } :
      await measurement(path, id, root, prior.sampleAt);
    if (compacted || contextFailed(dir)) {
      if (!mode) recordContextFailure(dir, 'compaction-observed-before-handover');
      if (mode) { console.log(compactedAlready); return 2; }
      if (event === 'Stop') console.log(JSON.stringify({ continue: false, stopReason: compactedAlready }));
      else if (event === 'PreToolUse') console.log(JSON.stringify({ hookSpecificOutput: {
        hookEventName: event, permissionDecision: 'deny', permissionDecisionReason: compactedAlready,
      } }));
      else console.log(JSON.stringify({ systemMessage: compactedAlready }));
      return 0;
    }
    const stage = stageOf(sample);
    // KAIF #235: a blocking Stop reason appears as an owner message in Codex.
    // Only defer the logical cut if this Stop will actually restart the loop.
    const restartLoop = process.env.KAIF_VISIBLE_LOOP_RESTART === '1' && existsSync(loop);
    const atCut = event === 'Stop' && stage?.[0] === CUT && !restartLoop;
    const measuredClosing = closingStage(prior, stage);
    const closing = atCut ? Math.max(measuredClosing, SOFT) : measuredClosing;
    const detail = sample && `KAIF Codex: ${sample.used} / ${sample.win} tokens (${Math.round(100 * sample.used / sample.win)}% used); ${sample.win - sample.used} remaining.`;
    const handoverReason = closing >= FORCE ? 'Execute $end-chat-force and save the handover.' :
      'Finish $end-chat-soft and save the handover.';
    if (manualMeasure) {
      const action = closing >= SOFT && !(stage?.[0] >= SOFT) ? handoverReason : stage?.[1];
      const observed = detail ? [detail, action].filter(Boolean).join(' ') : 'Current Codex window measurement unavailable.';
      console.log(observed);
      if (mode === '--measure-force') return closing >= FORCE ? 0 : sample ? 1 : 2;
      return !sample ? 2 : closing >= SOFT ? 0 : 1;
    }
    if (mode) return 2;
    // Let a fresh owner instruction finish its turn while keeping the handover pending.
    const turn = typeof ev.turn_id === 'string' ? ev.turn_id : '';
    const canDefer = closing >= SOFT;
    if (event === 'UserPromptSubmit') {
      if (ownerPrompt && canDefer) writeFileSync(allowedTurn, turn);
      else rmSync(allowedTurn, { force: true });
    }
    const ownerContinues = canDefer && readOwnerTurn(allowedTurn) === turn;
    if (stage?.[0] >= WARN && !existsSync(join(dir, 'refresh-off'))) markRefreshOff(dir);
    const sameWindow = prior.win === sample?.win && prior.model === (ev.model || prior.model);
    let level = sameWindow ? Math.min(prior.level || 0, stage?.[0] || 0) : 0;
    let msg = '';
    if (stage && stage[0] > level) {
      level = stage[0];
      msg = detail + (ownerContinues ? ' Finish the owner’s current request, then return to the pending handover.' : ' ' + stage[1]);
    }
    if (event === 'PreToolUse') {
      if (closing && !ownerContinues && (closing >= EXPEDITE || !existsSync(handoverStart)) && !handoverTool(ev, root)) {
        console.log(JSON.stringify({ hookSpecificOutput: { hookEventName: event, permissionDecision: 'deny',
          permissionDecisionReason: 'KAIF Codex: the measured window requires handover. ' + handoverReason } }));
      }
      return 0;
    }
    if (event === 'Stop') {
      rmSync(allowedTurn, { force: true });
      if (stage?.[0] >= SOFT) msg = detail + ' ' + stage[1];
      else if (atCut && !measuredClosing && !existsSync(handoverStart)) msg = detail + ' Start $end-chat-soft now.';
      else if (closing || existsSync(handoverStart)) msg = 'KAIF Codex: a handover is pending. ' + handoverReason;
      else if (restartLoop) msg ||= loopContinuation;
      else { msg = ''; level = Math.min(level, prior.level || 0); }
    }
    const tmp = seen + '.tmp';
    writeFileSync(tmp, JSON.stringify({ at: new Date().toISOString(), path, model: ev.model || prior.model,
      win: sample?.win, level, closing, sampleAt: sample?.recordEnd ?? prior.sampleAt }));
    renameSync(tmp, seen);
    if (msg) console.log(JSON.stringify(event === 'Stop' ? { decision: 'block', reason: msg } :
      { hookSpecificOutput: { hookEventName: event, additionalContext: msg } }));
    else if (event === 'Stop') console.log('{}');
    return 0;
  } finally { if (acquired) rmSync(lock, { recursive: true, force: true }); }
}
async function runCodexContext() {
  try { process.exitCode = await main(); }
  catch (err) { if (process.argv[2]) { console.error(err.message); process.exitCode = 2; } }
}

await runCodexContext();
