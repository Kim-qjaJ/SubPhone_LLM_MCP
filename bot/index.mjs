// Discord → Claude Code (headless) relay for the Phone MCP server.
// Runs inside Termux (proot Ubuntu) on the phone. Only ALLOWED_USER_ID can use it.
import { execFile, spawn } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { AttachmentBuilder, Client, Events, GatewayIntentBits, Partials } from 'discord.js';
import {
  BACKENDS, CLAUDE_MODELS, buildCommand, imageFromToolResponse, isAllowed, normalizeBackend, parseEnv, parserFor, parseToggleCommand, phoneMcpFromClaudeConfig, progressText,
  parseAgyModels, parseCodexModels, parseModelCommand,
  screenIsOn, shouldHandle, splitMessage, stripBotMention,
} from './lib.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const envPath = join(here, '.env');
if (existsSync(envPath)) {
  for (const [k, v] of Object.entries(parseEnv(readFileSync(envPath, 'utf8')))) {
    if (process.env[k] === undefined) process.env[k] = v;
  }
}

const config = {
  token: process.env.DISCORD_TOKEN,
  allowedUserId: process.env.ALLOWED_USER_ID,
  channelId: process.env.CHANNEL_ID || '',
  claudeBin: process.env.CLAUDE_BIN || 'claude',
  workDir: process.env.WORK_DIR || join(homedir(), 'phone-agent'),
  allowedTools: (process.env.ALLOWED_TOOLS || 'mcp__phone').split(',').map((s) => s.trim()).filter(Boolean),
  timeoutMs: Number(process.env.TIMEOUT_MIN || 10) * 60_000,
  model: process.env.CLAUDE_MODEL || '',
  // Other AI CLIs (see README). Extra args are split on spaces.
  backends: {
    claude: { bin: process.env.CLAUDE_BIN || 'claude', model: process.env.CLAUDE_MODEL || '', extraArgs: [] },
    gemini: {
      bin: process.env.GEMINI_BIN || 'agy',
      model: process.env.GEMINI_MODEL || '',
      extraArgs: splitArgs(process.env.GEMINI_ARGS ?? '--dangerously-skip-permissions --sandbox'),
    },
    codex: {
      bin: process.env.CODEX_BIN || 'codex',
      model: process.env.CODEX_MODEL || '',
      extraArgs: splitArgs(process.env.CODEX_ARGS
        ?? '--sandbox read-only -c mcp_servers.phone.default_tools_approval_mode="approve" -c features.shell_tool=false'),
    },
  },
};

function splitArgs(s) {
  return s.trim() ? s.trim().split(/\s+/) : [];
}

if (!config.token || !config.allowedUserId) {
  console.error('DISCORD_TOKEN and ALLOWED_USER_ID must be set (bot/.env).');
  process.exit(1);
}
mkdirSync(config.workDir, { recursive: true });

const SYSTEM_PROMPT = [
  'You are a phone agent. The user sends requests from Discord on another phone; they cannot see this phone\'s screen.',
  'Use the phone MCP tools to do the task, then report the outcome briefly in Korean (what you did and what you saw).',
  'Screen tools (get_screen, screenshot, tap, type_text, swipe, scroll, press_key, open_app) turn the screen on, so use them only when the request actually needs this phone\'s apps or screen.',
  'For plain conversation, questions, translation, writing, or anything you can answer yourself, reply directly without any phone tool. device_info and list_apps do not turn the screen on.',
  'Do not call lock_screen or keep_screen_on unless the user asks; the bot turns the screen off after the task by itself.',
  'Never make payments, purchases, transfers, or enter card/bank details. Never change security settings or delete data.',
  'Before an irreversible or outward-facing action (sending a message, posting, calling, ordering), stop and ask the user to confirm in your final reply instead of doing it.',
  'If a login, CAPTCHA, or verification blocks you, stop and say so.',
].join(' ');

// Per-channel (or per-thread) Claude Code session ids, kept across restarts.
const sessionsPath = join(here, 'sessions.json');
const sessions = existsSync(sessionsPath) ? JSON.parse(readFileSync(sessionsPath, 'utf8')) : {};
const saveSessions = () => writeFileSync(sessionsPath, JSON.stringify(sessions, null, 2));

// Bot settings changed by commands (e.g. !shot), kept across restarts. Screenshots default to off.
const settingsPath = join(here, 'settings.json');
const settings = {
  screenshot: false, mentionOnly: false, backend: 'claude', autoOff: true, showTools: true, models: {},
  ...(existsSync(settingsPath) ? JSON.parse(readFileSync(settingsPath, 'utf8')) : {}),
};
settings.models ??= {};

/** Model for a backend: chosen with !model, else the .env default ('' = the CLI's own default). */
const modelOf = (backend) => settings.models[backend] || config.backends[backend].model || '';

/** Models the backend's CLI offers right now (asks the CLI; Claude uses its fixed aliases). */
function listModels(backend) {
  if (backend === 'claude') return Promise.resolve(CLAUDE_MODELS);
  const b = config.backends[backend];
  const args = backend === 'gemini' ? ['models'] : ['debug', 'models'];
  return new Promise((resolve) => {
    execFile(b.bin, args, { timeout: 30_000, maxBuffer: 8 * 1024 * 1024 }, (err, stdout) => {
      if (err && !stdout) return resolve([]);
      resolve(backend === 'gemini' ? parseAgyModels(stdout) : parseCodexModels(stdout));
    });
  });
}
// Last list shown by `!model`, so `!model 3` picks from it.
const shownModels = {};
// !awake on: keep the screen on and skip auto-off. Not saved: the app forgets it when it restarts too.
let keepAwake = false;
const saveSettings = () => writeFileSync(settingsPath, JSON.stringify(settings, null, 2));

/** Phone MCP endpoint for screenshots: PHONE_MCP_URL/PHONE_MCP_TOKEN, else Claude Code's own `phone` server entry. */
function phoneMcp() {
  if (process.env.PHONE_MCP_URL) {
    const t = process.env.PHONE_MCP_TOKEN;
    return { url: process.env.PHONE_MCP_URL, authorization: t ? `Bearer ${t}` : null };
  }
  const path = join(homedir(), '.claude.json');
  return existsSync(path) ? phoneMcpFromClaudeConfig(readFileSync(path, 'utf8')) : null;
}

/** Calls a phone MCP tool directly (not through the AI) and returns the JSON-RPC response. */
async function callPhoneTool(name, args = {}) {
  const mcp = phoneMcp();
  if (!mcp) throw new Error('phone MCP 서버 설정을 찾지 못했습니다 (PHONE_MCP_URL 또는 claude mcp add).');
  const headers = { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' };
  if (mcp.authorization) headers.Authorization = mcp.authorization;
  const res = await fetch(mcp.url, {
    method: 'POST',
    headers,
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: args } }),
    signal: AbortSignal.timeout(30_000),
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

const toolText = (response) => response?.result?.content?.find((c) => c.type === 'text')?.text ?? '';

/** Takes a screenshot through the phone MCP server and returns a Discord attachment. */
async function captureScreen() {
  const { buffer } = imageFromToolResponse(await callPhoneTool('screenshot', { max_width: 720 }));
  return new AttachmentBuilder(buffer, { name: 'screen.jpg' });
}

/** After a job or !screen: turns the screen off if it is on, unless auto-off is disabled or !awake is on. */
async function autoScreenOff() {
  if (!settings.autoOff || keepAwake) return;
  try {
    if (screenIsOn(toolText(await callPhoneTool('device_info')))) await callPhoneTool('lock_screen');
  } catch (err) {
    console.error(`auto screen off failed: ${err.message}`);
  }
}

async function sendScreenshot(channel) {
  try {
    await channel.send({ files: [await captureScreen()] });
  } catch (err) {
    await channel.send(`📷 스크린샷 실패: ${err.message}`.slice(0, 1900));
  }
}

/** The single running job: the phone has one screen, so jobs never run in parallel. */
let current = null;

const AI_LABEL = { claude: 'Claude (Claude Code)', gemini: 'Gemini (Antigravity CLI)', codex: 'GPT (Codex CLI)' };

/** Session key per channel and AI: switching AI starts a separate conversation. Claude keeps the old key. */
const sessionKey = (backend, channelId) => (backend === 'claude' ? channelId : `${backend}:${channelId}`);

function runAgent(backend, prompt, sessionId, onEvent) {
  const b = config.backends[backend];
  const { cmd, args } = buildCommand(backend, {
    prompt, sessionId, systemPrompt: SYSTEM_PROMPT, model: modelOf(backend), bin: b.bin,
    allowedTools: config.allowedTools, extraArgs: b.extraArgs,
  });
  const env = { ...process.env };
  if (backend === 'codex' && !env.PHONE_MCP_TOKEN) {
    // Codex reads the phone MCP token from this variable (codex mcp add --bearer-token-env-var PHONE_MCP_TOKEN).
    const auth = phoneMcp()?.authorization;
    if (auth) env.PHONE_MCP_TOKEN = auth.replace(/^Bearer\s+/i, '');
  }
  const parse = parserFor(backend);
  const child = spawn(cmd, args, { cwd: config.workDir, env, stdio: ['ignore', 'pipe', 'pipe'] });
  let buffer = '';
  let stderr = '';
  child.on('error', (err) => { stderr += `\n${err.message}`; });
  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (chunk) => {
    buffer += chunk;
    let nl;
    while ((nl = buffer.indexOf('\n')) >= 0) {
      const line = buffer.slice(0, nl).trim();
      buffer = buffer.slice(nl + 1);
      if (line) for (const ev of parse(line)) onEvent(ev);
    }
  });
  child.stderr.setEncoding('utf8');
  child.stderr.on('data', (c) => { stderr = (stderr + c).slice(-2000); });
  const done = new Promise((resolve) => child.on('close', (code) => resolve({ code, stderr })));
  return { child, done };
}

async function handleJob(message, prompt) {
  const backend = settings.backend;
  const key = sessionKey(backend, message.channelId);
  const started = Date.now();
  const steps = [];
  const seenSteps = new Set();
  let result = null;
  let lastText = '';

  const status = await message.reply(`⏳ 작업 시작… (${AI_LABEL[backend]})`);
  let dirty = false;
  const ticker = setInterval(() => {
    if (!dirty) return;
    dirty = false;
    status.edit(progressText(steps, Date.now() - started, { showTools: settings.showTools })).catch(() => {});
  }, 2500);

  const { child, done } = runAgent(backend, prompt, sessions[key], (ev) => {
    if (ev.kind === 'session') { sessions[key] = ev.id; saveSessions(); }
    else if (ev.kind === 'tool') {
      if (ev.key !== undefined) { if (seenSteps.has(ev.key)) return; seenSteps.add(ev.key); }
      steps.push(ev.text); dirty = true;
    }
    else if (ev.kind === 'text') { lastText = ev.text; }
    else if (ev.kind === 'result') { result = result && !ev.text ? { ...ev, text: result.text } : ev; }
  });
  current = { child, channelId: key, started };
  const timer = setTimeout(() => { current && (current.timedOut = true); child.kill('SIGTERM'); }, config.timeoutMs);

  const { code, stderr } = await done;
  clearTimeout(timer);
  clearInterval(ticker);
  const timedOut = current?.timedOut;
  const stopped = current?.stopped;
  current = null;

  const secs = Math.round((Date.now() - started) / 1000);
  let header;
  let body;
  if (stopped) { header = `⏹️ 중지됨 (${secs}초, 단계 ${steps.length}개)`; body = lastText; }
  else if (timedOut) { header = `⌛ 시간 초과로 중지 (${secs}초, 단계 ${steps.length}개)`; body = lastText; }
  else if (result) {
    header = `${result.isError ? '⚠️ 오류' : '✅ 완료'} (${secs}초, 단계 ${steps.length}개)`;
    body = result.text || lastText;
  } else {
    header = `⚠️ ${AI_LABEL[backend]}가 비정상 종료됨 (code ${code})`;
    body = stderr.trim() ? '```\n' + stderr.trim().slice(-1500) + '\n```' : '';
  }
  await status.edit(header).catch(() => {});
  for (const chunk of splitMessage(body || '(응답 없음)')) {
    await message.channel.send(chunk);
  }
  if (settings.screenshot) await sendScreenshot(message.channel);
  await autoScreenOff();
}

const client = new Client({
  intents: [GatewayIntentBits.Guilds, GatewayIntentBits.GuildMessages, GatewayIntentBits.MessageContent,
    GatewayIntentBits.DirectMessages],
  partials: [Partials.Channel],
});

client.once(Events.ClientReady, (c) => {
  console.log(`Logged in as ${c.user.tag}. Allowed user: ${config.allowedUserId}. Work dir: ${config.workDir}`);
});

client.on(Events.MessageCreate, async (message) => {
  if (message.author.bot) return;
  const ctx = {
    authorId: message.author.id,
    channelId: message.channelId,
    parentId: message.channel?.parentId ?? null,
    isDM: message.channel?.isDMBased?.() ?? false,
  };
  if (!isAllowed(ctx, config)) return;

  const repliedToBot = message.mentions?.repliedUser?.id === client.user.id;
  const { mentioned, text } = stripBotMention(message.content, client.user.id, repliedToBot);
  if (!shouldHandle({ mentionMode: settings.mentionOnly, isDM: ctx.isDM, mentioned, text })) return;

  try {
    if (text === '!help') {
      await message.reply([
        '메시지를 보내면 공기계의 AI(기본 Claude Code)가 폰을 조작합니다. 같은 채널(스레드)에서는 대화가 이어집니다.',
        '`!new` 새 대화 시작 · `!stop` 진행 중인 작업 중지 · `!status` 상태 확인',
        '`!shot on` / `!shot off` 작업 후 스크린샷 첨부 켜기/끄기 (기본 꺼짐) · `!screen` 지금 화면 보기',
        '`!ai claude` / `!ai gemini` / `!ai codex` 사용할 AI 바꾸기 (`!ai`로 현재 확인)',
        '`!model` 지금 AI의 모델 목록 보기 · `!model 번호` 또는 `!model 이름`으로 바꾸기 · `!model default` 기본값으로',
        '`!mention on` / `!mention off` 서버 채널에서 봇을 멘션한 메시지에만 반응 (기본 꺼짐, DM은 항상 반응)',
        '`!autooff on` / `!autooff off` 작업이 끝나면 화면 자동으로 끄기 (기본 켜짐)',
        '`!awake on` / `!awake off` 화면 계속 켜두기 (켜 두는 동안 자동 끄기 안 함, 봇 재시작 시 해제)',
        '`!steps on` / `!steps off` 진행 메시지에 사용 중인 도구 표시 (끄면 시간·단계 수만, 기본 켜짐)',
      ].join('\n'));
      return;
    }
    if (text === '!new') {
      delete sessions[sessionKey(settings.backend, message.channelId)];
      saveSessions();
      await message.reply('🆕 새 대화를 시작합니다.');
      return;
    }
    if (text === '!stop') {
      if (!current) { await message.reply('진행 중인 작업이 없습니다.'); return; }
      current.stopped = true;
      current.child.kill('SIGTERM');
      return;
    }
    if (text === '!status') {
      const busy = current ? `작업 중 (${Math.round((Date.now() - current.started) / 1000)}초째)` : '대기 중';
      await message.reply(`상태: ${busy} · AI: ${AI_LABEL[settings.backend]} (${modelOf(settings.backend) || '기본 모델'}) · 이 채널 세션: ${sessions[sessionKey(settings.backend, message.channelId)] ? '있음' : '없음'} · 스크린샷 첨부: ${settings.screenshot ? '켜짐' : '꺼짐'} · 멘션 필요: ${settings.mentionOnly ? '켜짐' : '꺼짐'} · 화면 자동 끄기: ${settings.autoOff ? '켜짐' : '꺼짐'} · 화면 계속 켜기: ${keepAwake ? '켜짐' : '꺼짐'} · 도구 표시: ${settings.showTools ? '켜짐' : '꺼짐'}`);
      return;
    }
    if (text === '!shot' || text.startsWith('!shot ')) {
      const want = parseToggleCommand(text);
      if (want === undefined) { await message.reply('사용법: `!shot on` 또는 `!shot off`'); return; }
      if (want !== null) { settings.screenshot = want; saveSettings(); }
      await message.reply(`📷 작업 후 스크린샷 첨부: ${settings.screenshot ? '켜짐' : '꺼짐'}`);
      return;
    }
    if (text === '!ai' || text.startsWith('!ai ')) {
      const arg = text.split(/\s+/)[1];
      if (arg === undefined) {
        await message.reply(`지금 AI: ${AI_LABEL[settings.backend]}\n바꾸기: ${BACKENDS.map((b) => `\`!ai ${b}\``).join(' · ')}`);
        return;
      }
      const backend = normalizeBackend(arg);
      if (!backend) { await message.reply(`모르는 AI입니다. ${BACKENDS.map((b) => `\`!ai ${b}\``).join(' · ')} 중에서 고르세요.`); return; }
      if (current) { await message.reply('⏳ 작업 중에는 AI를 바꿀 수 없습니다.'); return; }
      settings.backend = backend;
      saveSettings();
      await message.reply(`🤖 AI를 ${AI_LABEL[backend]}(으)로 바꿨습니다. 대화는 AI마다 따로 이어집니다.`);
      return;
    }
    if (text === '!model' || text.startsWith('!model ')) {
      const backend = settings.backend;
      const cmd = parseModelCommand(text);
      if (cmd.action === 'show') {
        const wait = await message.reply('모델 목록을 불러오는 중…');
        const list = await listModels(backend);
        shownModels[backend] = list;
        const now = modelOf(backend) || '기본 모델 (CLI 기본값)';
        const lines = list.map((m, i) => `${i + 1}. \`${m.id}\`${m.label && m.label !== m.id ? ` ${m.label}` : ''}${m.id === modelOf(backend) ? ' ✅' : ''}`);
        const body = [`🧠 ${AI_LABEL[backend]} 지금 모델: **${now}**`,
          ...(lines.length ? lines : ['(목록을 받지 못했습니다. `!model 이름`으로 직접 지정할 수 있습니다.)']),
          '바꾸기: `!model 번호` 또는 `!model 이름` · 되돌리기: `!model default`'].join('\n');
        const [first, ...rest] = splitMessage(body);
        await wait.edit(first);
        for (const chunk of rest) await message.channel.send(chunk);
        return;
      }
      if (current) { await message.reply('⏳ 작업 중에는 모델을 바꿀 수 없습니다.'); return; }
      if (cmd.action === 'invalid') { await message.reply('모델 이름이 올바르지 않습니다. `!model`로 목록을 확인하세요.'); return; }
      if (cmd.action === 'reset') {
        delete settings.models[backend];
        saveSettings();
        await message.reply(`🧠 ${AI_LABEL[backend]} 모델을 기본값으로 되돌렸습니다${config.backends[backend].model ? ` (${config.backends[backend].model})` : ''}.`);
        return;
      }
      let name = cmd.name;
      if (cmd.action === 'pick') {
        const m = shownModels[backend]?.[cmd.index];
        if (!m) { await message.reply('그 번호가 없습니다. 먼저 `!model`로 목록을 보세요.'); return; }
        name = m.id;
      }
      settings.models[backend] = name;
      saveSettings();
      await message.reply(`🧠 ${AI_LABEL[backend]} 모델을 \`${name}\`(으)로 바꿨습니다. 다음 메시지부터 적용됩니다.`);
      return;
    }
    if (text === '!mention' || text.startsWith('!mention ')) {
      const want = parseToggleCommand(text);
      if (want === undefined) { await message.reply('사용법: `!mention on` 또는 `!mention off`'); return; }
      if (want !== null) { settings.mentionOnly = want; saveSettings(); }
      await message.reply(settings.mentionOnly
        ? `🔔 멘션 모드 켜짐: 서버 채널에서는 <@${client.user.id}> 멘션(또는 봇 메시지에 답장)한 메시지에만 반응합니다. \`!\` 명령어와 DM은 그대로 받습니다.`
        : '🔕 멘션 모드 꺼짐: 모든 메시지에 반응합니다.');
      return;
    }
    if (text === '!screen') {
      if (current) { await message.reply('⏳ 작업 중에는 화면을 따로 찍지 않습니다. 끝난 뒤 다시 시도하세요.'); return; }
      await sendScreenshot(message.channel);
      await autoScreenOff();
      return;
    }
    if (text === '!autooff' || text.startsWith('!autooff ')) {
      const want = parseToggleCommand(text);
      if (want === undefined) { await message.reply('사용법: `!autooff on` 또는 `!autooff off`'); return; }
      if (want !== null) { settings.autoOff = want; saveSettings(); }
      await message.reply(`🌙 작업 후 화면 자동 끄기: ${settings.autoOff ? '켜짐' : '꺼짐'}${keepAwake ? ' (지금은 `!awake on` 상태라 끄지 않음)' : ''}`);
      return;
    }
    if (text === '!awake' || text.startsWith('!awake ')) {
      const want = parseToggleCommand(text);
      if (want === undefined) { await message.reply('사용법: `!awake on` 또는 `!awake off`'); return; }
      if (want === null) { await message.reply(`☀️ 화면 계속 켜기: ${keepAwake ? '켜짐' : '꺼짐'}`); return; }
      if (current) { await message.reply('⏳ 작업 중에는 바꿀 수 없습니다. 끝난 뒤 다시 시도하세요.'); return; }
      const r = await callPhoneTool('keep_screen_on', { on: want });
      if (r?.error || r?.result?.isError) { await message.reply(`⚠️ 실패: ${(r.error?.message ?? toolText(r)).slice(0, 300)}`); return; }
      keepAwake = want;
      if (!want) await autoScreenOff();
      await message.reply(want
        ? '☀️ 화면을 켜고 계속 켜 둡니다. `!awake off`로 해제하세요.'
        : `☀️ 화면 계속 켜기 해제${settings.autoOff ? ', 화면을 껐습니다.' : '. 화면은 평소처럼 시간이 지나면 꺼집니다.'}`);
      return;
    }
    if (text === '!steps' || text.startsWith('!steps ')) {
      const want = parseToggleCommand(text);
      if (want === undefined) { await message.reply('사용법: `!steps on` 또는 `!steps off`'); return; }
      if (want !== null) { settings.showTools = want; saveSettings(); }
      await message.reply(`🔧 진행 메시지의 도구 표시: ${settings.showTools ? '켜짐' : '꺼짐 (작업 중 · 시간 · 단계 수만 표시)'}`);
      return;
    }
    if (current) {
      await message.reply('⏳ 다른 작업이 진행 중입니다. 끝난 뒤 다시 보내거나 `!stop`으로 중지하세요.');
      return;
    }
    await handleJob(message, text);
  } catch (err) {
    console.error(err);
    await message.reply(`⚠️ 봇 오류: ${err.message}`).catch(() => {});
  }
});

for (const sig of ['SIGINT', 'SIGTERM']) {
  process.on(sig, () => {
    current?.child.kill('SIGTERM');
    client.destroy();
    process.exit(0);
  });
}

await client.login(config.token);
