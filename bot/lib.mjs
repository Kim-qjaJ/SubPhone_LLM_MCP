// Pure helpers (no Discord / process dependencies) so they can be unit tested with `node --test`.

/** Parses a simple KEY=VALUE env file. Ignores blank lines and # comments; strips matching quotes. */
export function parseEnv(text) {
  const out = {};
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith('#')) continue;
    const eq = line.indexOf('=');
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    let value = line.slice(eq + 1).trim();
    if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
      value = value.slice(1, -1);
    }
    out[key] = value;
  }
  return out;
}

/** Splits text into chunks that fit Discord's 2000-char message limit, preferring line breaks. */
export function splitMessage(text, max = 1900) {
  const chunks = [];
  let rest = text ?? '';
  while (rest.length > max) {
    let cut = rest.lastIndexOf('\n', max);
    if (cut < max / 2) cut = max;
    chunks.push(rest.slice(0, cut));
    rest = rest.slice(cut).replace(/^\n/, '');
  }
  if (rest.length > 0 || chunks.length === 0) chunks.push(rest);
  return chunks;
}

/** One-line description of a tool call for the progress message. Never shows typed text. */
export function describeToolUse(name, input = {}) {
  const short = name.replace(/^mcp__phone__/, '');
  const args = { ...input };
  if (short === 'type_text' && typeof args.text === 'string') {
    args.text = `<${args.text.length} chars>`;
  }
  delete args.return_screen;
  const json = Object.keys(args).length ? JSON.stringify(args) : '';
  const s = `${short}${json ? ' ' + json : ''}`;
  return s.length > 90 ? s.slice(0, 89) + '…' : s;
}

/**
 * Interprets one stream-json line from `claude -p --output-format stream-json --verbose`.
 * Returns a list of events: {kind:'session', id} | {kind:'tool', text} | {kind:'text', text}
 * | {kind:'result', text, isError, turns, durationMs, sessionId}.
 */
export function parseStreamLine(line) {
  let msg;
  try {
    msg = JSON.parse(line);
  } catch {
    return [];
  }
  const events = [];
  if (msg.type === 'system' && msg.subtype === 'init' && msg.session_id) {
    events.push({ kind: 'session', id: msg.session_id });
  } else if (msg.type === 'assistant' && Array.isArray(msg.message?.content)) {
    for (const block of msg.message.content) {
      if (block.type === 'tool_use') events.push({ kind: 'tool', text: describeToolUse(block.name, block.input) });
      else if (block.type === 'text' && block.text?.trim()) events.push({ kind: 'text', text: block.text.trim() });
    }
  } else if (msg.type === 'result') {
    events.push({
      kind: 'result',
      text: typeof msg.result === 'string' ? msg.result : '',
      isError: Boolean(msg.is_error) || msg.subtype !== 'success',
      turns: msg.num_turns ?? 0,
      durationMs: msg.duration_ms ?? 0,
      sessionId: msg.session_id,
    });
  }
  return events;
}

/**
 * Builds the progress message shown while a job runs. Keeps the last few tool lines,
 * or with showTools=false only the elapsed time and step count.
 */
export function progressText(steps, elapsedMs, { maxSteps = 12, showTools = true } = {}) {
  const secs = Math.round(elapsedMs / 1000);
  if (!showTools) return `⏳ 작업 중… (${secs}초 · ${steps.length}단계)`;
  const shown = steps.slice(-maxSteps);
  const hidden = steps.length - shown.length;
  const lines = [`⏳ 작업 중… (${secs}초)`];
  if (hidden > 0) lines.push(`… 이전 단계 ${hidden}개`);
  for (const s of shown) lines.push(`🔧 ${s}`);
  return lines.join('\n');
}

/** Whether a Discord message author/channel may use the bot. */
export function isAllowed({ authorId, channelId, parentId, isDM }, { allowedUserId, channelId: onlyChannel }) {
  if (!allowedUserId || authorId !== allowedUserId) return false;
  if (!onlyChannel || isDM) return true;
  return channelId === onlyChannel || parentId === onlyChannel;
}

/**
 * Finds the phone MCP server's URL and Authorization header in Claude Code's ~/.claude.json
 * (user-scope `mcpServers.phone`). Returns null when it is not there.
 */
export function phoneMcpFromClaudeConfig(jsonText, serverName = 'phone') {
  let cfg;
  try {
    cfg = JSON.parse(jsonText);
  } catch {
    return null;
  }
  const s = cfg?.mcpServers?.[serverName];
  if (!s?.url) return null;
  const headers = s.headers ?? {};
  const authKey = Object.keys(headers).find((k) => k.toLowerCase() === 'authorization');
  return { url: s.url, authorization: authKey ? headers[authKey] : null };
}

/** Pulls the first image out of a JSON-RPC tools/call response. Throws with the tool's message on failure. */
export function imageFromToolResponse(response) {
  if (response?.error) throw new Error(response.error.message ?? 'MCP error');
  const result = response?.result;
  const content = Array.isArray(result?.content) ? result.content : [];
  if (result?.isError) {
    const text = content.find((c) => c.type === 'text')?.text ?? 'tool error';
    throw new Error(text);
  }
  const image = content.find((c) => c.type === 'image' && typeof c.data === 'string');
  if (!image) throw new Error('no image in result');
  return { buffer: Buffer.from(image.data, 'base64'), mimeType: image.mimeType ?? 'image/jpeg' };
}

/** Parses `!cmd`, `!cmd on`, `!cmd off` (also 켜/꺼). Returns true/false, null for a status query, undefined if invalid. */
export function parseToggleCommand(text) {
  const arg = text.trim().split(/\s+/)[1]?.toLowerCase();
  if (arg === undefined) return null;
  if (['on', '켜', '켜기', 'true', '1'].includes(arg)) return true;
  if (['off', '꺼', '끄기', 'false', '0'].includes(arg)) return false;
  return undefined;
}

/** Kept for compatibility with older callers. */
export const parseShotCommand = parseToggleCommand;

/**
 * Removes mentions of the bot (<@id> or <@!id>) from a message. `mentioned` is true when the bot
 * was mentioned in the text or when the message replies to the bot with a ping (repliedToBot).
 */
export function stripBotMention(content, botId, repliedToBot = false) {
  const re = new RegExp(`<@!?${botId}>`, 'g');
  const mentioned = re.test(content) || repliedToBot;
  const text = content.replace(new RegExp(`<@!?${botId}>`, 'g'), ' ').replace(/\s+/g, ' ').trim();
  return { mentioned, text };
}

/** In mention mode, guild messages need a mention unless they are commands; DMs never need one. */
export function shouldHandle({ mentionMode, isDM, mentioned, text }) {
  if (!text) return false;
  if (!mentionMode || isDM) return true;
  return mentioned || text.startsWith('!');
}

// ------------------------------------------------------------------ multiple AI backends

export const BACKENDS = ['claude', 'gemini', 'codex'];

/** Accepts names/aliases like "gpt", "openai", "제미나이", "클로드". Returns a backend id or null. */
export function normalizeBackend(name) {
  const n = (name ?? '').trim().toLowerCase();
  if (['claude', 'claude-code', 'cc', '클로드'].includes(n)) return 'claude';
  if (['gemini', 'agy', 'antigravity', 'google', '제미나이', '제미니'].includes(n)) return 'gemini';
  if (['codex', 'gpt', 'openai', 'chatgpt', '지피티', '코덱스'].includes(n)) return 'codex';
  return null;
}

/**
 * Builds the command line for one turn.
 * opts: { prompt, sessionId, systemPrompt, model, bin, allowedTools, extraArgs }
 */
export function buildCommand(backend, opts) {
  const { prompt, sessionId, systemPrompt, model, bin, allowedTools = ['mcp__phone'], extraArgs = [] } = opts;
  if (backend === 'claude') {
    const args = ['-p', prompt, '--output-format', 'stream-json', '--verbose',
      '--append-system-prompt', systemPrompt, '--allowedTools', ...allowedTools];
    if (sessionId) args.push('--resume', sessionId);
    if (model) args.push('--model', model);
    return { cmd: bin || 'claude', args: [...args, ...extraArgs] };
  }
  if (backend === 'gemini') {
    // Antigravity CLI has no system-prompt flag: the instructions go in front of the first prompt.
    const text = sessionId ? prompt : `${systemPrompt}\n\nUser request: ${prompt}`;
    const args = ['-p', text, '--output-format', 'stream-json'];
    if (sessionId) args.push('--conversation', sessionId);
    if (model) args.push('--model', model);
    return { cmd: bin || 'agy', args: [...args, ...extraArgs] };
  }
  if (backend === 'codex') {
    const text = sessionId ? prompt : `${systemPrompt}\n\nUser request: ${prompt}`;
    const common = ['--json', '--skip-git-repo-check'];
    if (model) common.push('-m', model);
    const args = sessionId
      ? ['exec', ...common, ...extraArgs, 'resume', sessionId, text]
      : ['exec', ...common, ...extraArgs, text];
    return { cmd: bin || 'codex', args };
  }
  throw new Error(`unknown backend: ${backend}`);
}

/** Antigravity CLI (`agy -p --output-format stream-json`) line → events (same shape as parseStreamLine). */
export function parseAgyLine(line) {
  let msg;
  try { msg = JSON.parse(line); } catch { return []; }
  const events = [];
  if (msg.event === 'init' && msg.conversation_id) {
    events.push({ kind: 'session', id: msg.conversation_id });
  } else if (msg.event === 'step_update' && msg.step_update) {
    const s = msg.step_update;
    if (s.step_type === 'agent_response' || s.step_type === 'user_input') return events;
    if (s.state === 'ACTIVE' || s.state === 'DONE') {
      const key = `${s.step_index}`;
      const name = s.tool_name ?? s.tool ?? s.name ?? s.mcp_tool_name ?? s.step_type;
      const args = s.arguments ?? s.args ?? s.input ?? s.tool_input;
      events.push({ kind: 'tool', key, text: describeToolUse(String(name), typeof args === 'object' && args ? args : {}) });
    }
  } else if (msg.event === 'result' && msg.result) {
    const r = msg.result;
    events.push({
      kind: 'result',
      text: (r.response ?? '').trim(),
      isError: r.status !== 'SUCCESS',
      turns: r.num_turns ?? 0,
      durationMs: Math.round((r.duration_seconds ?? 0) * 1000),
      sessionId: r.conversation_id,
    });
  } else if (msg.event === 'error') {
    events.push({ kind: 'text', text: `오류: ${msg.error?.message ?? JSON.stringify(msg.error ?? msg).slice(0, 300)}` });
  }
  return events;
}

/** Codex CLI (`codex exec --json`) line → events. */
export function parseCodexLine(line) {
  let msg;
  try { msg = JSON.parse(line); } catch { return []; }
  const events = [];
  if (msg.type === 'thread.started' && msg.thread_id) {
    events.push({ kind: 'session', id: msg.thread_id });
  } else if (msg.type === 'item.started' && msg.item) {
    const it = msg.item;
    if (it.type === 'mcp_tool_call') {
      const args = typeof it.arguments === 'string' ? safeJson(it.arguments) : it.arguments;
      events.push({ kind: 'tool', key: it.id, text: describeToolUse(`mcp__${it.server ?? 'phone'}__${it.tool ?? '?'}`, args ?? {}) });
    } else if (it.type === 'command_execution') {
      events.push({ kind: 'tool', key: it.id, text: `shell: ${String(it.command ?? '').slice(0, 80)}` });
    }
  } else if (msg.type === 'item.completed' && msg.item?.type === 'agent_message' && msg.item.text) {
    events.push({ kind: 'text', text: msg.item.text.trim() });
  } else if (msg.type === 'turn.completed') {
    events.push({ kind: 'result', text: '', isError: false, turns: 1, durationMs: 0 });
  } else if (msg.type === 'turn.failed' || msg.type === 'error') {
    const m = msg.error?.message ?? msg.message ?? 'Codex error';
    events.push({ kind: 'result', text: `오류: ${m}`, isError: true, turns: 0, durationMs: 0 });
  }
  return events;
}

function safeJson(s) {
  try { return JSON.parse(s); } catch { return {}; }
}

/** Whether a device_info text says the screen is on. */
export function screenIsOn(deviceInfoText) {
  return /screen_on:\s*true/.test(deviceInfoText ?? '');
}

/** Picks the line parser for a backend. */
export function parserFor(backend) {
  return backend === 'gemini' ? parseAgyLine : backend === 'codex' ? parseCodexLine : parseStreamLine;
}

/** Claude Code model aliases (always the latest of each family); full ids like claude-opus-5-5 also work. */
export const CLAUDE_MODELS = [
  { id: 'fable', label: 'Fable (최상위)' },
  { id: 'opus', label: 'Opus' },
  { id: 'sonnet', label: 'Sonnet' },
  { id: 'haiku', label: 'Haiku (빠름)' },
];

/** Model names go to the CLI as one argument; refuse anything that could look like a flag or carry spaces. */
export function isValidModelName(name) {
  return typeof name === 'string' && /^[A-Za-z0-9][A-Za-z0-9._:[\]-]{0,79}$/.test(name);
}

/** `agy models` output: "id<TAB>label" lines (other lines such as "Fetching…" are ignored). */
export function parseAgyModels(text) {
  return text.split('\n').map((l) => l.split('\t')).filter((p) => p.length >= 2 && isValidModelName(p[0].trim()))
    .map(([id, label]) => ({ id: id.trim(), label: label.trim() }));
}

/** `codex debug models` JSON: the models shown in Codex's own picker. */
export function parseCodexModels(jsonText) {
  try {
    return (JSON.parse(jsonText).models ?? []).filter((m) => m.visibility === 'list' && isValidModelName(m.slug))
      .map((m) => ({ id: m.slug, label: m.display_name || m.slug }));
  } catch {
    return [];
  }
}

/**
 * `!model` → { action: 'show' }, `!model default` → { action: 'reset' },
 * `!model 3` → { action: 'pick', index: 2 }, `!model opus` → { action: 'set', name }, bad name → { action: 'invalid' }.
 */
export function parseModelCommand(text) {
  const arg = text.trim().split(/\s+/)[1];
  if (arg === undefined) return { action: 'show' };
  if (['default', 'reset', '기본', '기본값'].includes(arg.toLowerCase())) return { action: 'reset' };
  if (/^\d{1,3}$/.test(arg)) return { action: 'pick', index: Number(arg) - 1 };
  return isValidModelName(arg) ? { action: 'set', name: arg } : { action: 'invalid' };
}
