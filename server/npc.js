'use strict';

// NPS 内网穿透客户端（ehang-io/nps 0.26.x 的 npc）
// 客户端版镜像用它连接「别人的 NPS 服务端」，隧道、客户端记录都在服务端配置，
// 本地面板只负责：服务端地址、vkey、连接方式，以及进程的启停与日志。

const fs = require('fs');
const path = require('path');
const { spawn, spawnSync } = require('child_process');

const DATA_DIR = process.env.DATA_DIR || '/console-data';
const NPC_DIR = path.join(DATA_DIR, 'npc');
const CONF_FILE = path.join(NPC_DIR, 'config.json');
const NPC_BIN = process.env.NPC_BIN || '/opt/nps/npc';
const NPC_VERSION = process.env.NPS_VERSION || '0.26.10';

const DEFAULTS = {
  server: '',      // 形如 1.2.3.4:8024 或 nps.example.com:8024
  vkey: '',        // 服务端「客户端」里生成的那串 key
  type: 'tcp',     // tcp / udp / ws / wss / kcp
  enabled: true
};

const TYPES = ['tcp', 'udp', 'ws', 'wss', 'kcp'];

let proc = null;
let startedAt = 0;
let logs = [];
let manualStop = false;
let restartTimer = null;
const partial = { stdout: '', stderr: '' };

function log(line) {
  const text = String(line).replace(/\s+$/, '');
  if (!text) return;
  logs.push(text);
  if (logs.length > 300) logs.shift();
  console.log('[npc] ' + text);
}

function readConfig() {
  try {
    const raw = JSON.parse(fs.readFileSync(CONF_FILE, 'utf8'));
    return Object.assign({}, DEFAULTS, raw || {});
  } catch (e) {
    return Object.assign({}, DEFAULTS);
  }
}

function writeConfig(cfg) {
  fs.mkdirSync(NPC_DIR, { recursive: true });
  fs.writeFileSync(CONF_FILE, JSON.stringify(cfg, null, 2), { mode: 0o600 });
  try { fs.chmodSync(CONF_FILE, 0o600); } catch (e) { /* 忽略 */ }
}

function normalize(input) {
  return {
    server: String(input.server || '').trim().slice(0, 200),
    vkey: String(input.vkey || '').trim().slice(0, 200),
    type: TYPES.indexOf(String(input.type || '').trim()) >= 0 ? String(input.type).trim() : 'tcp',
    enabled: input.enabled === undefined ? true : !!input.enabled
  };
}

function validate(cfg) {
  if (!cfg.server) return '请填写 NPS 服务端地址';
  if (!/^[A-Za-z0-9._\-\:\[\]]+$/.test(cfg.server)) return '服务端地址格式不正确（形如 1.2.3.4:8024）';
  if (cfg.server.indexOf(':') < 0) return '服务端地址需要带端口，例如 1.2.3.4:8024';
  if (!cfg.vkey) return '请填写 vkey（服务端「客户端」页面生成）';
  if (!/^[A-Za-z0-9]+$/.test(cfg.vkey)) return 'vkey 只包含字母和数字';
  if (TYPES.indexOf(cfg.type) < 0) return '连接方式不支持';
  return '';
}

// npc -version 输出形如 "npc 0.26.10"，取不到就返回空
let versionCache = null;
function npcVersion() {
  if (versionCache !== null) return versionCache;
  let raw = '';
  ['-version', '--version', '-v'].some(function (flag) {
    const r = spawnSync(NPC_BIN, [flag], { encoding: 'utf8', timeout: 3000 });
    if (r && r.error) return false;
    raw = String((r && (r.stdout || r.stderr)) || '').trim();
    return !!raw;
  });
  const m = raw.match(/v?\d+\.\d+\.\d+(?:[-+][0-9A-Za-z.\-]+)?/);
  versionCache = m ? m[0] : '';
  return versionCache;
}

function args(cfg) {
  const a = ['-server=' + cfg.server, '-vkey=' + cfg.vkey, '-type=' + cfg.type];
  return a;
}

function state() {
  const cfg = readConfig();
  return {
    config: cfg,
    version: npcVersion(),
    binary: NPC_BIN,
    exists: fs.existsSync(NPC_BIN),
    status: {
      running: !!proc,
      pid: proc ? proc.pid : 0,
      startedAt: startedAt || null,
      uptime: startedAt ? Math.floor((Date.now() - startedAt) / 1000) : 0
    },
    logs: logs.slice(-150)
  };
}

function spawnNpc(cfg) {
  return new Promise(function (resolve, reject) {
    const p = spawn(NPC_BIN, args(cfg), { stdio: ['ignore', 'pipe', 'pipe'] });
    proc = p;

    ['stdout', 'stderr'].forEach(function (name) {
      p[name].on('data', function (chunk) {
        partial[name] += chunk.toString('utf8');
        const lines = partial[name].split(/\r?\n/);
        partial[name] = lines.pop();
        lines.forEach(log);
      });
    });

    p.once('spawn', function () {
      startedAt = Date.now();
      log('[console] 已启动 npc (pid ' + p.pid + ')');
      resolve();
    });

    p.once('error', function (e) {
      log('[console] 无法启动 npc: ' + e.message);
      if (proc === p) { proc = null; startedAt = 0; }
      reject(new Error('无法启动 npc: ' + e.message));
    });

    p.on('exit', function (code, signal) {
      if (proc === p) { proc = null; startedAt = 0; }
      log('[console] npc 退出 code=' + code + ' signal=' + (signal || ''));
      if (!manualStop && readConfig().enabled) {
        clearTimeout(restartTimer);
        restartTimer = setTimeout(function () {
          start(readConfig()).catch(function (e) { log('[console] 重启失败: ' + e.message); });
        }, 8000);
      }
    });
  });
}

async function stop() {
  clearTimeout(restartTimer);
  const p = proc;
  if (!p) return;
  manualStop = true;
  await new Promise(function (resolve) {
    p.once('exit', function () { resolve(); });
    p.kill('SIGTERM');
    setTimeout(function () { if (proc === p) p.kill('SIGKILL'); }, 4000);
  });
  manualStop = false;
  log('[console] npc 已停止');
}

async function start(cfg) {
  if (proc) await stop();
  const invalid = validate(cfg);
  if (invalid) throw new Error(invalid);
  logs = [];
  partial.stdout = '';
  partial.stderr = '';
  await spawnNpc(cfg);
}

async function bootStart() {
  const cfg = readConfig();
  if (!cfg.enabled) return;
  if (!cfg.server || !cfg.vkey) {
    log('[console] 未配置服务端地址/vkey，跳过自动启动');
    return;
  }
  await start(cfg);
}

module.exports = { state, readConfig, writeConfig, normalize, validate, start, stop, bootStart };
