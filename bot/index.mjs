// Discord → Claude Code (headless) relay for the Phone MCP server.
// Runs inside Termux (proot Ubuntu) on the phone. Only ALLOWED_USER_ID can use it.
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { AttachmentBuilder, Client, Events, GatewayIntentBits, Partials } from 'discord.js';
import {
  imageFromToolResponse, isAllowed, parseEnv, parseStreamLine, parseToggleCommand, phoneMcpFromClaudeConfig, progressText,
  shouldHandle, splitMessage, stripBotMention,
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
};

if (!config.token || !config.allowedUserId) {
  console.error('DISCORD_TOKEN and ALLOWED_USER_ID must be set (bot/.env).');
  process.exit(1);
}
mkdirSync(config.workDir, { recursive: true });

const SYSTEM_PROMPT = [
  'You are a phone agent. The user sends requests from Discord on another phone; they cannot see this phone\'s screen.',
  'Use the phone MCP tools to do the task, then report the outcome briefly in Korean (what you did and what you saw).',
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
const settings = { screenshot: false, mentionOnly: false, ...(existsSync(settingsPath) ? JSON.parse(readFileSync(settingsPath, 'utf8')) : {}) };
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

/** Takes a screenshot through the phone MCP server and returns a Discord attachment. */
async function captureScreen() {
  const mcp = phoneMcp();
  if (!mcp) throw new Error('phone MCP 서버 설정을 찾지 못했습니다 (PHONE_MCP_URL 또는 claude mcp add).');
  const headers = { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' };
  if (mcp.authorization) headers.Authorization = mcp.authorization;
  const res = await fetch(mcp.url, {
    method: 'POST',
    headers,
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name: 'screenshot', arguments: { max_width: 720 } } }),
    signal: AbortSignal.timeout(30_000),
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const { buffer } = imageFromToolResponse(await res.json());
  return new AttachmentBuilder(buffer, { name: 'screen.jpg' });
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

function runClaude(prompt, sessionId, onEvent) {
  const args = ['-p', prompt, '--output-format', 'stream-json', '--verbose',
    '--append-system-prompt', SYSTEM_PROMPT, '--allowedTools', ...config.allowedTools];
  if (sessionId) args.push('--resume', sessionId);
  if (config.model) args.push('--model', config.model);

  const child = spawn(config.claudeBin, args, { cwd: config.workDir, stdio: ['ignore', 'pipe', 'pipe'] });
  let buffer = '';
  let stderr = '';
  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (chunk) => {
    buffer += chunk;
    let nl;
    while ((nl = buffer.indexOf('\n')) >= 0) {
      const line = buffer.slice(0, nl).trim();
      buffer = buffer.slice(nl + 1);
      if (line) for (const ev of parseStreamLine(line)) onEvent(ev);
    }
  });
  child.stderr.setEncoding('utf8');
  child.stderr.on('data', (c) => { stderr = (stderr + c).slice(-2000); });
  const done = new Promise((resolve) => child.on('close', (code) => resolve({ code, stderr })));
  return { child, done };
}

async function handleJob(message, prompt) {
  const key = message.channelId;
  const started = Date.now();
  const steps = [];
  let result = null;
  let lastText = '';

  const status = await message.reply('⏳ 작업 시작…');
  let dirty = false;
  const ticker = setInterval(() => {
    if (!dirty) return;
    dirty = false;
    status.edit(progressText(steps, Date.now() - started)).catch(() => {});
  }, 2500);

  const { child, done } = runClaude(prompt, sessions[key], (ev) => {
    if (ev.kind === 'session') { sessions[key] = ev.id; saveSessions(); }
    else if (ev.kind === 'tool') { steps.push(ev.text); dirty = true; }
    else if (ev.kind === 'text') { lastText = ev.text; }
    else if (ev.kind === 'result') { result = ev; }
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
    header = `⚠️ Claude Code가 비정상 종료됨 (code ${code})`;
    body = stderr.trim() ? '```\n' + stderr.trim().slice(-1500) + '\n```' : '';
  }
  await status.edit(header).catch(() => {});
  for (const chunk of splitMessage(body || '(응답 없음)')) {
    await message.channel.send(chunk);
  }
  if (settings.screenshot) await sendScreenshot(message.channel);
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
        '메시지를 보내면 공기계의 Claude Code가 폰을 조작합니다. 같은 채널(스레드)에서는 대화가 이어집니다.',
        '`!new` 새 대화 시작 · `!stop` 진행 중인 작업 중지 · `!status` 상태 확인',
        '`!shot on` / `!shot off` 작업 후 스크린샷 첨부 켜기/끄기 (기본 꺼짐) · `!screen` 지금 화면 보기',
        '`!mention on` / `!mention off` 서버 채널에서 봇을 멘션한 메시지에만 반응 (기본 꺼짐, DM은 항상 반응)',
      ].join('\n'));
      return;
    }
    if (text === '!new') {
      delete sessions[message.channelId];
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
      await message.reply(`상태: ${busy} · 이 채널 세션: ${sessions[message.channelId] ? '있음' : '없음'} · 스크린샷 첨부: ${settings.screenshot ? '켜짐' : '꺼짐'} · 멘션 필요: ${settings.mentionOnly ? '켜짐' : '꺼짐'}`);
      return;
    }
    if (text === '!shot' || text.startsWith('!shot ')) {
      const want = parseToggleCommand(text);
      if (want === undefined) { await message.reply('사용법: `!shot on` 또는 `!shot off`'); return; }
      if (want !== null) { settings.screenshot = want; saveSettings(); }
      await message.reply(`📷 작업 후 스크린샷 첨부: ${settings.screenshot ? '켜짐' : '꺼짐'}`);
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
