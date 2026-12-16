import { test } from 'node:test';
import assert from 'node:assert/strict';
import { describeToolUse, isAllowed, parseEnv, parseStreamLine, progressText, screenIsOn, splitMessage } from '../lib.mjs';

test('parseEnv reads keys, skips comments, strips quotes', () => {
  const env = parseEnv('# c\nA=1\n\nB = "two words"\nC=\'x=y\'\nbad line\n');
  assert.deepEqual(env, { A: '1', B: 'two words', C: 'x=y' });
});

test('splitMessage keeps chunks under the limit and prefers newlines', () => {
  const text = Array.from({ length: 100 }, (_, i) => `line ${i} ${'x'.repeat(30)}`).join('\n');
  const chunks = splitMessage(text, 500);
  assert.ok(chunks.length > 1);
  for (const c of chunks) assert.ok(c.length <= 500);
  assert.equal(chunks.join('\n'), text);
  assert.deepEqual(splitMessage(''), ['']);
  assert.equal(splitMessage('x'.repeat(1200), 500).length, 3);
});

test('describeToolUse hides typed text and strips the server prefix', () => {
  const s = describeToolUse('mcp__phone__type_text', { text: 'secret password', submit: true });
  assert.ok(!s.includes('secret'));
  assert.equal(s, 'type_text {"text":"<15 chars>","submit":true}');
  assert.equal(describeToolUse('mcp__phone__get_screen', { return_screen: true }), 'get_screen');
});

test('parseStreamLine maps init, tool_use, text and result', () => {
  assert.deepEqual(parseStreamLine('{"type":"system","subtype":"init","session_id":"abc"}'), [{ kind: 'session', id: 'abc' }]);
  const assistant = JSON.stringify({
    type: 'assistant',
    message: { content: [{ type: 'text', text: ' 열게요 ' }, { type: 'tool_use', name: 'mcp__phone__open_app', input: { name: '설정' } }] },
  });
  assert.deepEqual(parseStreamLine(assistant), [
    { kind: 'text', text: '열게요' },
    { kind: 'tool', text: 'open_app {"name":"설정"}' },
  ]);
  const [r] = parseStreamLine('{"type":"result","subtype":"success","is_error":false,"result":"OK","num_turns":3,"duration_ms":1200,"session_id":"abc"}');
  assert.equal(r.kind, 'result');
  assert.equal(r.text, 'OK');
  assert.equal(r.isError, false);
  assert.equal(parseStreamLine('{"type":"result","subtype":"error_max_turns","is_error":false}')[0].isError, true);
  assert.deepEqual(parseStreamLine('not json'), []);
  assert.deepEqual(parseStreamLine('{"type":"rate_limit_event"}'), []);
});

test('progressText shows the latest steps only', () => {
  const steps = Array.from({ length: 15 }, (_, i) => `step${i}`);
  const t = progressText(steps, 4200, { maxSteps: 12 });
  assert.ok(t.startsWith('⏳ 작업 중… (4초)'));
  assert.ok(t.includes('이전 단계 3개'));
  assert.ok(!t.includes('step2\n') && t.includes('step14'));
});

test('progressText with showTools=false shows only time and step count', () => {
  assert.equal(progressText(['tap {"id":3}', 'get_screen'], 12_400, { showTools: false }), '⏳ 작업 중… (12초 · 2단계)');
});

test('screenIsOn reads device_info', () => {
  assert.equal(screenIsOn('battery: 80%\nscreen_on: true, locked: false, secure_lock: false'), true);
  assert.equal(screenIsOn('screen_on: false, locked: true'), false);
  assert.equal(screenIsOn(''), false);
});

test('isAllowed accepts only the owner, in the configured channel, its threads, or DMs', () => {
  const cfg = { allowedUserId: 'me', channelId: 'ch' };
  assert.equal(isAllowed({ authorId: 'other', channelId: 'ch', isDM: false }, cfg), false);
  assert.equal(isAllowed({ authorId: 'me', channelId: 'ch', isDM: false }, cfg), true);
  assert.equal(isAllowed({ authorId: 'me', channelId: 'thread', parentId: 'ch', isDM: false }, cfg), true);
  assert.equal(isAllowed({ authorId: 'me', channelId: 'elsewhere', parentId: null, isDM: false }, cfg), false);
  assert.equal(isAllowed({ authorId: 'me', channelId: 'dm', isDM: true }, cfg), true);
  assert.equal(isAllowed({ authorId: 'me', channelId: 'any', isDM: false }, { allowedUserId: 'me', channelId: '' }), true);
  assert.equal(isAllowed({ authorId: 'me', channelId: 'any' }, { allowedUserId: '' }), false);
});

test('phoneMcpFromClaudeConfig reads url and auth header case-insensitively', async () => {
  const { phoneMcpFromClaudeConfig } = await import('../lib.mjs');
  const json = JSON.stringify({ mcpServers: { phone: { type: 'http', url: 'http://127.0.0.1:8765/mcp', headers: { authorization: 'Bearer t' } } } });
  assert.deepEqual(phoneMcpFromClaudeConfig(json), { url: 'http://127.0.0.1:8765/mcp', authorization: 'Bearer t' });
  assert.equal(phoneMcpFromClaudeConfig('{}'), null);
  assert.equal(phoneMcpFromClaudeConfig('not json'), null);
  assert.deepEqual(phoneMcpFromClaudeConfig(JSON.stringify({ mcpServers: { phone: { url: 'u' } } })), { url: 'u', authorization: null });
});

test('imageFromToolResponse returns the image or throws the tool message', async () => {
  const { imageFromToolResponse } = await import('../lib.mjs');
  const ok = { result: { content: [{ type: 'image', data: Buffer.from('jpg').toString('base64'), mimeType: 'image/jpeg' }, { type: 'text', text: 'scale' }] } };
  assert.equal(imageFromToolResponse(ok).buffer.toString(), 'jpg');
  assert.throws(() => imageFromToolResponse({ result: { isError: true, content: [{ type: 'text', text: 'secure window' }] } }), /secure window/);
  assert.throws(() => imageFromToolResponse({ error: { message: 'bad' } }), /bad/);
  assert.throws(() => imageFromToolResponse({ result: { content: [] } }), /no image/);
});

test('parseShotCommand understands on/off in English and Korean', async () => {
  const { parseShotCommand } = await import('../lib.mjs');
  assert.equal(parseShotCommand('!shot'), null);
  assert.equal(parseShotCommand('!shot on'), true);
  assert.equal(parseShotCommand('!shot 꺼'), false);
  assert.equal(parseShotCommand('!shot maybe'), undefined);
});

test('stripBotMention removes <@id> and <@!id> and reports the mention', async () => {
  const { stripBotMention } = await import('../lib.mjs');
  assert.deepEqual(stripBotMention('<@123> 설정 열어줘', '123'), { mentioned: true, text: '설정 열어줘' });
  assert.deepEqual(stripBotMention('와이파이 <@!123>  켜줘', '123'), { mentioned: true, text: '와이파이 켜줘' });
  assert.deepEqual(stripBotMention('<@999> 안녕', '123'), { mentioned: false, text: '<@999> 안녕' });
  assert.deepEqual(stripBotMention('그거 해줘', '123', true), { mentioned: true, text: '그거 해줘' });
});

test('shouldHandle: mention mode needs a mention in servers, except commands and DMs', async () => {
  const { shouldHandle } = await import('../lib.mjs');
  assert.equal(shouldHandle({ mentionMode: false, isDM: false, mentioned: false, text: '해줘' }), true);
  assert.equal(shouldHandle({ mentionMode: true, isDM: false, mentioned: false, text: '해줘' }), false);
  assert.equal(shouldHandle({ mentionMode: true, isDM: false, mentioned: true, text: '해줘' }), true);
  assert.equal(shouldHandle({ mentionMode: true, isDM: false, mentioned: false, text: '!mention off' }), true);
  assert.equal(shouldHandle({ mentionMode: true, isDM: true, mentioned: false, text: '해줘' }), true);
  assert.equal(shouldHandle({ mentionMode: true, isDM: false, mentioned: true, text: '' }), false);
});

test('normalizeBackend maps aliases', async () => {
  const { normalizeBackend } = await import('../lib.mjs');
  assert.equal(normalizeBackend('GPT'), 'codex');
  assert.equal(normalizeBackend('제미나이'), 'gemini');
  assert.equal(normalizeBackend('agy'), 'gemini');
  assert.equal(normalizeBackend('claude'), 'claude');
  assert.equal(normalizeBackend('llama'), null);
});

test('buildCommand: claude, gemini (agy) and codex, new and resumed', async () => {
  const { buildCommand } = await import('../lib.mjs');
  const base = { prompt: '설정 열어줘', systemPrompt: 'SYS', model: '', allowedTools: ['mcp__phone'] };
  const c = buildCommand('claude', { ...base, sessionId: 's1', bin: '/opt/claude' });
  assert.equal(c.cmd, '/opt/claude');
  assert.deepEqual(c.args.slice(0, 2), ['-p', '설정 열어줘']);
  assert.ok(c.args.includes('--append-system-prompt') && c.args.includes('--resume') && c.args.includes('s1'));

  const g = buildCommand('gemini', { ...base, extraArgs: ['--sandbox'] });
  assert.equal(g.cmd, 'agy');
  assert.ok(g.args[1].startsWith('SYS') && g.args[1].includes('설정 열어줘'));
  assert.deepEqual(g.args.slice(2), ['--output-format', 'stream-json', '--sandbox']);
  const g2 = buildCommand('gemini', { ...base, sessionId: 'conv-1' });
  assert.equal(g2.args[1], '설정 열어줘');
  assert.ok(g2.args.includes('--conversation') && g2.args.includes('conv-1'));

  const x = buildCommand('codex', { ...base, extraArgs: ['--sandbox', 'read-only'] });
  assert.deepEqual(x.args.slice(0, 5), ['exec', '--json', '--skip-git-repo-check', '--sandbox', 'read-only']);
  assert.ok(x.args.at(-1).startsWith('SYS'));
  const x2 = buildCommand('codex', { ...base, sessionId: 't-1' });
  assert.deepEqual(x2.args.slice(-3), ['resume', 't-1', '설정 열어줘']);
});

test('parseAgyLine maps init, tool steps and result (real agy 1.5.25 output shape)', async () => {
  const { parseAgyLine } = await import('../lib.mjs');
  assert.deepEqual(parseAgyLine('{"event":"init","conversation_id":"c1","init":{"model":"m"}}'), [{ kind: 'session', id: 'c1' }]);
  assert.deepEqual(parseAgyLine('{"event":"step_update","step_update":{"step_index":1,"state":"ACTIVE","step_type":"agent_response","text_delta":"OK"}}'), []);
  const [t] = parseAgyLine('{"event":"step_update","step_update":{"step_index":2,"state":"ACTIVE","step_type":"call_mcp_tool","tool_name":"mcp__phone__tap","arguments":{"id":3}}}');
  assert.equal(t.kind, 'tool');
  assert.equal(t.key, '2');
  assert.equal(t.text, 'tap {"id":3}');
  const [r] = parseAgyLine('{"event":"result","result":{"conversation_id":"c1","status":"SUCCESS","response":"OK\\n","duration_seconds":5.1,"num_turns":1}}');
  assert.deepEqual(r, { kind: 'result', text: 'OK', isError: false, turns: 1, durationMs: 5100, sessionId: 'c1' });
});

test('parseCodexLine maps thread, mcp calls, messages and turn end', async () => {
  const { parseCodexLine } = await import('../lib.mjs');
  assert.deepEqual(parseCodexLine('{"type":"thread.started","thread_id":"t1"}'), [{ kind: 'session', id: 't1' }]);
  const [t] = parseCodexLine('{"type":"item.started","item":{"id":"i1","type":"mcp_tool_call","server":"phone","tool":"open_app","arguments":{"name_or_package":"설정"}}}');
  assert.equal(t.text, 'open_app {"name_or_package":"설정"}');
  assert.deepEqual(parseCodexLine('{"type":"item.completed","item":{"id":"i2","type":"agent_message","text":"완료 "}}'), [{ kind: 'text', text: '완료' }]);
  assert.equal(parseCodexLine('{"type":"turn.completed","usage":{}}')[0].kind, 'result');
  assert.equal(parseCodexLine('{"type":"turn.failed","error":{"message":"quota"}}')[0].isError, true);
});

test('model command parsing and validation', async () => {
  const { parseModelCommand, isValidModelName, parseAgyModels, parseCodexModels } = await import('../lib.mjs');
  assert.deepEqual(parseModelCommand('!model'), { action: 'show' });
  assert.deepEqual(parseModelCommand('!model default'), { action: 'reset' });
  assert.deepEqual(parseModelCommand('!model 3'), { action: 'pick', index: 2 });
  assert.deepEqual(parseModelCommand('!model claude-opus-5-5'), { action: 'set', name: 'claude-opus-5-5' });
  assert.deepEqual(parseModelCommand('!model --dangerous'), { action: 'invalid' });
  assert.equal(isValidModelName('gpt-6.3-astra'), true);
  assert.equal(isValidModelName('a b'), false);
  assert.deepEqual(parseAgyModels('Fetching available models...\ngemini-4-neon-high\tGemini 4 Neon (High)\n'),
    [{ id: 'gemini-4-neon-high', label: 'Gemini 4 Neon (High)' }]);
  assert.deepEqual(parseCodexModels('{"models":[{"slug":"gpt-6.3-astra","display_name":"GPT-6.3-Astra","visibility":"list"},{"slug":"x","visibility":"hide"}]}'),
    [{ id: 'gpt-6.3-astra', label: 'GPT-6.3-Astra' }]);
  assert.deepEqual(parseCodexModels('not json'), []);
});
