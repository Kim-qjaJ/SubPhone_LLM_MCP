// Registers the phone MCP server with Antigravity CLI (agy) and Codex CLI, copying the URL and token
// from Claude Code's `phone` entry in ~/.claude.json. Never prints the token.
// Usage (inside Ubuntu on the phone): node register-other-clis.mjs [--agy-bin PATH] [--codex-bin PATH]
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { phoneMcpFromClaudeConfig } from './lib.mjs';

const argv = process.argv.slice(2);
const opt = (name, dflt) => { const i = argv.indexOf(name); return i >= 0 ? argv[i + 1] : dflt; };
const agyBin = opt('--agy-bin', join(homedir(), '.local/bin/agy'));
const codexBin = opt('--codex-bin', 'codex');

const mcp = phoneMcpFromClaudeConfig(readFileSync(join(homedir(), '.claude.json'), 'utf8'));
if (!mcp?.authorization) throw new Error('phone MCP entry with an Authorization header not found in ~/.claude.json (run claude mcp add first)');
const token = mcp.authorization.replace(/^Bearer\s+/i, '');

function run(cmd, args) {
  try {
    execFileSync(cmd, args, { stdio: ['ignore', 'pipe', 'pipe'] });
    return true;
  } catch (e) {
    const err = (e.stderr?.toString() || e.message).replaceAll(token, '<token>');
    console.error(`${cmd}: failed: ${err.slice(0, 300)}`);
    return false;
  }
}

if (existsSync(agyBin) || agyBin === 'agy') {
  if (run(agyBin, ['mcp', 'add', '--type', 'http', '--header', `Authorization: Bearer ${token}`, 'phone', mcp.url])) console.log(`agy: phone → ${mcp.url}`);
} else {
  console.log(`agy not found at ${agyBin}, skipped`);
}
if (run(codexBin, ['mcp', 'add', 'phone', '--url', mcp.url, '--bearer-token-env-var', 'PHONE_MCP_TOKEN'])) {
  console.log(`codex: phone → ${mcp.url} (token from $PHONE_MCP_TOKEN; the bot sets it automatically)`);
}
