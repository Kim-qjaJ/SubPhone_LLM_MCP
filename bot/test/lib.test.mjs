import { test } from 'node:test';
import assert from 'node:assert/strict';
import { describeToolUse, isAllowed, parseEnv, parseStreamLine, progressText, splitMessage } from '../lib.mjs';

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
  const t = progressText(steps, 4200, 12);
  assert.ok(t.startsWith('⏳ 작업 중… (4초)'));
  assert.ok(t.includes('이전 단계 3개'));
  assert.ok(!t.includes('step2\n') && t.includes('step14'));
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
