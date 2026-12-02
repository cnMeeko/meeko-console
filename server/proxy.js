'use strict';

// EasyTier 动态端口代理（自动转发）
// 局域网里没装 EasyTier 的裸设备，访问 http://本机:8666/目标IP[:端口]（不写端口默认 80）
// 就能拿到一个临时端口（40000-50000 自动分配），由本机经 EasyTier 虚拟网卡转发到对端子网。
// 默认 TTL 300 秒，到期自动关端口；连接记录保留 7 天，过期自动删除。

const http = require('http');
const net = require('net');
const fs = require('fs');
const path = require('path');

const DIR = path.join(process.env.DATA_DIR || '/data', 'proxy');
const CONFIG_FILE = path.join(DIR, 'config.json');
const RECORDS_FILE = path.join(DIR, 'records.jsonl');
const RECORD_KEEP_DAYS = 7;
const IDLE_SEC = Number(process.env.MEEKO_IDLE_SEC) || 300;   // 5 分钟没有数据就释放
const MAX_TTL = 7200;   // 最长存活，防止一直有请求把端口永久占着
const MAX_TUNNELS = 20;
const MAX_CONN_PER_TUNNEL = 50;

// 浏览器（Chrome/Edge/Safari）会直接拦截这些端口，报 ERR_UNSAFE_PORT，控制口不能选这些
const BROWSER_BLOCKED = [1,7,9,11,13,15,17,19,20,21,22,23,25,37,42,43,53,77,79,87,95,101,102,103,104,109,110,111,113,115,117,119,123,135,137,139,143,161,179,389,427,465,512,513,514,515,526,530,531,532,540,548,554,556,563,587,6000,6566,6665,6666,6667,6668,6669,6697,10080];
function isBlockedPort(p) { return BROWSER_BLOCKED.indexOf(Number(p)) >= 0; }

const DEFAULTS = {
  enabled: false,
  port: Number(process.env.MEEKO_CTRL_PORT) || 8666,
  minPort: 40000,
  maxPort: 50000,
  ttl: 300,
  token: ''
};

let cfg = Object.assign({}, DEFAULTS);
let ctrl = null;
let boundPort = null;   // 控制口实际在监听的端口
let ctrlError = '';
let healing = false;
let records = [];
let pruneTimer = null;
let idleTimer = null;
const tunnels = new Map();

function pad(n) { return String(n).padStart(2, '0'); }
function stamp(d) {
  const t = d || new Date();
  return t.getFullYear() + '-' + pad(t.getMonth() + 1) + '-' + pad(t.getDate())
    + ' ' + pad(t.getHours()) + ':' + pad(t.getMinutes()) + ':' + pad(t.getSeconds());
}

function readConfig() {
  try {
    const raw = JSON.parse(fs.readFileSync(CONFIG_FILE, 'utf8'));
    cfg = Object.assign({}, DEFAULTS, raw && typeof raw === 'object' ? raw : {});
  } catch (e) {
    cfg = Object.assign({}, DEFAULTS);
  }
  // 安装向导写的端口（ports.env → MEEKO_CTRL_PORT）优先级最高：
  // 老数据目录里的 config.json 可能还留着旧端口（如 20000），必须以向导为准
  const envPort = Number(process.env.MEEKO_CTRL_PORT);
  const valid = Number.isInteger(envPort) && envPort >= 1024 && envPort <= 65535;
  if (valid) cfg.port = envPort;
  else if (Number(cfg.port) === 20000 || Number(cfg.port) === 6666) cfg.port = DEFAULTS.port;   // 20000 / 6666 都是历史默认，6666 被浏览器拦截
  return cfg;
}

function writeConfig() {
  try {
    fs.mkdirSync(DIR, { recursive: true });
    fs.writeFileSync(CONFIG_FILE, JSON.stringify(cfg, null, 2));
  } catch (e) {}
}

function loadRecords() {
  records = [];
  try {
    fs.readFileSync(RECORDS_FILE, 'utf8').split('\n').forEach(function (line) {
      if (!line.trim()) return;
      try {
        const r = JSON.parse(line);
        if (r && r.at) records.push(r);
      } catch (e) {}
    });
  } catch (e) {}
  pruneRecords();
  return records;
}

// 连接记录只保留 7 天，超过的直接从文件里抹掉
function pruneRecords() {
  const limit = Date.now() - RECORD_KEEP_DAYS * 24 * 60 * 60 * 1000;
  const keep = records.filter(function (r) {
    const t = new Date(String(r.at).replace(' ', 'T')).getTime();
    return isFinite(t) ? t >= limit : false;
  });
  const changed = keep.length !== records.length;
  records = keep;
  if (changed) {
    try {
      fs.mkdirSync(DIR, { recursive: true });
      fs.writeFileSync(RECORDS_FILE, records.map(function (r) { return JSON.stringify(r); }).join('\n') + (records.length ? '\n' : ''));
    } catch (e) {}
  }
  return records;
}

function addRecord(item) {
  const rec = Object.assign({ at: stamp() }, item);
  records.push(rec);
  if (records.length > 500) records = records.slice(-500);
  try {
    fs.mkdirSync(DIR, { recursive: true });
    fs.appendFileSync(RECORDS_FILE, JSON.stringify(rec) + '\n');
  } catch (e) {}
  return rec;
}

/* ----------------------------- 隧道 ----------------------------- */

// 有连接 / 有数据就续命：空闲 5 分钟才释放
function touch(t) {
  if (!t) return;
  t.lastActiveAt = Date.now();
  t.expireAt = t.lastActiveAt + t.idleSec * 1000;
}

function tunnelView(t) {
  const now = Date.now();
  return {
    local_port: t.localPort,
    target: t.host + ':' + t.port,
    created_at: stamp(new Date(t.createdAt)),
    expire_at: stamp(new Date(t.expireAt)),
    remaining: Math.max(0, Math.floor((t.expireAt - now) / 1000)),
    idle: Math.max(0, Math.floor((now - t.lastActiveAt) / 1000)),
    ttl: t.idleSec,
    connections: t.connections,
    bytes: t.bytes
  };
}

function portFree(port) {
  return new Promise(function (resolve) {
    const srv = net.createServer();
    srv.once('error', function () { resolve(false); });
    srv.once('listening', function () { srv.close(function () { resolve(true); }); });
    srv.listen(port, '0.0.0.0');
  });
}

async function pickPort() {
  const min = Math.max(1, Number(cfg.minPort) || DEFAULTS.minPort);
  const max = Math.min(65535, Number(cfg.maxPort) || DEFAULTS.maxPort);
  const used = new Set();
  tunnels.forEach(function (t) { used.add(t.localPort); });
  const span = max - min + 1;
  const start = Math.floor(Math.random() * Math.max(1, span));
  for (let i = 0; i < span && i < 400; i++) {
    const p = min + ((start + i) % span);
    if (used.has(p)) continue;
    if (await portFree(p)) return p;
  }
  return 0;
}

function closeTunnel(localPort, reason) {
  const t = tunnels.get(localPort);
  if (!t) return false;
  try { t.server.close(); } catch (e) {}
  t.connections = 0;
  t.sockets.forEach(function (s) { try { s.destroy(); } catch (e) {} });
  tunnels.delete(localPort);
  console.log('[proxy] 已释放端口 ' + localPort + ' → ' + t.host + ':' + t.port + (reason ? '（' + reason + '）' : ''));
  return true;
}

async function createTunnel(target, ttl) {
  const parsed = parseTarget(target);
  if (!parsed) throw new Error('目标地址格式应为 IP:端口，例如 192.168.3.100:80');
  const sec = Math.min(MAX_TTL, Math.max(30, Number(ttl) || Number(cfg.ttl) || DEFAULTS.ttl));

  // 同一目标已有隧道就直接复用，避免端口被刷爆
  for (const t of tunnels.values()) {
    if (t.host === parsed.host && t.port === parsed.port) {
      touch(t);
      addRecord({ target: parsed.host + ':' + parsed.port, local_port: t.localPort, ttl: t.idleSec, reused: true });
      return { tunnel: t, reused: true };
    }
  }
  if (tunnels.size >= MAX_TUNNELS) throw new Error('活跃隧道已达上限 ' + MAX_TUNNELS + ' 条');

  const localPort = await pickPort();
  if (!localPort) throw new Error('端口池已用尽（' + cfg.minPort + '-' + cfg.maxPort + '）');

  const t = {
    localPort: localPort,
    host: parsed.host,
    port: parsed.port,
    ttl: sec,
    idleSec: IDLE_SEC,
    createdAt: Date.now(),
    lastActiveAt: Date.now(),
    hardStopAt: Date.now() + MAX_TTL * 1000,
    expireAt: Date.now() + IDLE_SEC * 1000,
    connections: 0,
    bytes: 0,
    sockets: new Set(),
    timer: null,
    server: null
  };

  t.server = net.createServer(function (client) {
    if (t.connections >= MAX_CONN_PER_TUNNEL) {
      try { client.destroy(); } catch (e) {}
      return;
    }
    t.connections += 1;
    t.sockets.add(client);
    touch(t);
    const upstream = net.createConnection({ host: t.host, port: t.port });
    t.sockets.add(upstream);
    let closed = false;
    function done() {
      if (closed) return;
      closed = true;
      t.connections = Math.max(0, t.connections - 1);
      t.sockets.delete(client);
      t.sockets.delete(upstream);
      try { client.destroy(); } catch (e) {}
      try { upstream.destroy(); } catch (e) {}
    }
    client.on('error', done);
    upstream.on('error', function () {
      console.log('[proxy] 转发失败 ' + t.host + ':' + t.port + '（请确认对端子网代理已生效）');
      done();
    });
    client.on('close', done);
    upstream.on('close', done);
    client.on('data', function (b) { t.bytes += b.length; touch(t); });
    upstream.on('data', function (b) { t.bytes += b.length; touch(t); });
    client.pipe(upstream);
    upstream.pipe(client);
  });

  await new Promise(function (resolve, reject) {
    t.server.once('error', function (e) { reject(new Error('无法监听 ' + localPort + '：' + e.message)); });
    t.server.listen(localPort, '0.0.0.0', resolve);
  });

  tunnels.set(localPort, t);
  addRecord({ target: t.host + ':' + t.port, local_port: localPort, ttl: sec, reused: false });
  console.log('[proxy] 新建隧道 ' + localPort + ' → ' + t.host + ':' + t.port + '，TTL ' + sec + ' 秒');
  return { tunnel: t, reused: false };
}

function parseTarget(raw) {
  // 只填 IP / 域名时默认走 80，支持 /192.168.3.3 这种写法
  const s = String(raw || '').trim().replace(/\/+$/, '');
  const m = s.match(/^([0-9a-zA-Z\.\-_]+)(?::(\d{1,5}))?$/);
  if (!m) return null;
  const port = m[2] ? Number(m[2]) : 80;
  if (!port || port < 1 || port > 65535) return null;
  return { host: m[1], port: port };
}

/* -------------------------- 控制 HTTP 服务 -------------------------- */

function authOk(req, url) {
  if (!cfg.token) return true;
  const header = String(req.headers.authorization || '');
  return url.searchParams.get('token') === cfg.token || header === 'Bearer ' + cfg.token;
}

function json(res, code, data) {
  const body = JSON.stringify(data);
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(body);
}

function hostOf() {
  return NetInterfaces();
}

// 排序：192.168/16 优先，其次 10/8、172.16/12，最后其它；跳过 169.254 链路本地
function scoreIp(ip) {
  if (/^169\.254\./.test(ip)) return -10;
  if (/^192\.168\./.test(ip)) return 100;
  if (/^10\./.test(ip)) return 80;
  if (/^172\.(1[6-9]|2[0-9]|3[01])\./.test(ip)) return 60;
  if (/^127\./.test(ip)) return -20;
  if (/^100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\./.test(ip)) return 40;
  return 20;
}

function bestIp() {
    const forced = String(process.env.MEEKO_LAN_IP || '').trim();
    if (forced) return forced;
    const ips = NetInterfaces().slice().sort(function (a, b) { return scoreIp(b) - scoreIp(a); });
    return ips[0] || '127.0.0.1';
}

function hostOfList() {
  const forced = String(process.env.MEEKO_LAN_IP || '').trim();
  const ips = NetInterfaces().slice().sort(function (a, b) { return scoreIp(b) - scoreIp(a); });
  if (forced && ips.indexOf(forced) < 0) ips.unshift(forced);
  else if (forced) { ips.splice(ips.indexOf(forced), 1); ips.unshift(forced); }
  return ips;
}

// 302 跳转时优先沿用浏览器访问控制口所用的地址，避免多网卡时跳到不可达的 IP
function pickHost(req) {
  const raw = String((req && req.headers && req.headers.host) || '');
  const name = raw.replace(/^\[/, '').split(']')[0].split(':')[0].trim();
  if (name && name !== 'localhost' && !/^127\./.test(name)) return name;
  return bestIp();
}

function NetInterfaces() {
  const out = [];
  try {
    const os = require('os');
    const itf = os.networkInterfaces();
    Object.keys(itf).forEach(function (name) {
      (itf[name] || []).forEach(function (a) {
        if (a && a.family === 'IPv4' && !a.internal) out.push(a.address);
      });
    });
  } catch (e) {}
  return out;
}

function handle(req, res) {
  const url = new URL(req.url, 'http://127.0.0.1');
  const route = url.pathname.replace(/\/+$/, '') || '/';
  if (req.method !== 'GET' && req.method !== 'DELETE') return json(res, 405, { code: 405, message: '只支持 GET / DELETE' });

  if (route === '/health') {
    return json(res, 200, { status: 'ok', active_tunnels: tunnels.size, records: records.length });
  }
  if (!authOk(req, url)) return json(res, 401, { code: 401, message: '缺少或错误的 token' });

  if (route === '/list') {
    const list = [];
    tunnels.forEach(function (t) { list.push(tunnelView(t)); });
    return json(res, 200, { code: 0, data: list });
  }

  if (route === '/close') {
    const port = Number(url.searchParams.get('port'));
    if (!closeTunnel(port, '手动关闭')) return json(res, 404, { code: 404, message: '没有这个端口上的隧道' });
    return json(res, 200, { code: 0, message: '已关闭' });
  }

  if (route === '/check') {
    const parsed = parseTarget(url.searchParams.get('target'));
    if (!parsed) return json(res, 400, { code: 400, message: 'target 格式应为 IP[:端口]，不填端口默认 80' });
    const started = Date.now();
    const sock = net.createConnection({ host: parsed.host, port: parsed.port });
    const finish = function (ok) {
      try { sock.destroy(); } catch (e) {}
      return json(res, 200, { code: 0, reachable: ok, latency_ms: Date.now() - started, target: parsed.host + ':' + parsed.port });
    };
    sock.once('connect', function () { finish(true); });
    sock.once('error', function () { finish(false); });
    sock.setTimeout(3000, function () { finish(false); });
    return;
  }

  let target = '';
  if (route === '/open') {
    target = url.searchParams.get('target') || '';
  } else if (route !== '/') {
    target = route.replace(/^\//, '');
  }
  if (!target) {
    return json(res, 400, { code: 400, message: '用法：GET /目标IP[:端口]?ttl=300，端口默认 80' });
  }

  createTunnel(target, url.searchParams.get('ttl')).then(function (r) {
    const t = r.tunnel;
    const host = pickHost(req);
    const payload = {
      proxy_url: 'http://' + host + ':' + t.localPort,
      target: t.host + ':' + t.port,
      local_port: t.localPort,
      ttl: t.idleSec,
      expire_at: stamp(new Date(t.expireAt)),
      reused: r.reused
    };
    if (r.reused) payload.remaining_seconds = Math.max(0, Math.floor((t.expireAt - Date.now()) / 1000));
    // 浏览器直接访问 /目标IP:端口 时，302 跳到隧道端口，省得手动复制 proxy_url；
    // 脚本 / curl 拿到的是 JSON，想强制 JSON 加 ?json=1
    const accept = String(req.headers.accept || '');
    if (url.searchParams.get('json') !== '1' && /text\/html/i.test(accept)) {
      console.log('[proxy] 浏览器访问 ' + t.host + ':' + t.port + ' → 跳转 ' + payload.proxy_url);
      res.writeHead(302, {
        Location: payload.proxy_url,
        'Cache-Control': 'no-store',
        'Content-Type': 'text/html; charset=utf-8'
      });
      return res.end('<!doctype html><meta http-equiv="refresh" content="0;url=' + payload.proxy_url
        + '"><p>正在跳转：<a href="' + payload.proxy_url + '">' + payload.proxy_url + '</a></p>');
    }
    return json(res, r.reused ? 200 : 201, { code: 0, data: payload });
  }).catch(function (e) {
    return json(res, 500, { code: 500, message: e.message });
  });
}

/* ----------------------------- 启停 ----------------------------- */

function start() {
  return new Promise(function (resolve, reject) {
    if (ctrl) return resolve(true);
    readConfig();
    loadRecords();
    if (!pruneTimer) {
      pruneTimer = setInterval(function () { pruneRecords(); }, 6 * 60 * 60 * 1000);
      if (pruneTimer.unref) pruneTimer.unref();
    }
    // 每 10 秒扫一次：空闲超过 5 分钟（或存活超过硬上限）的隧道直接关掉
    if (!idleTimer) {
      idleTimer = setInterval(function () {
        const now = Date.now();
        tunnels.forEach(function (t) {
          if (now - t.lastActiveAt >= t.idleSec * 1000) {
            const g = t.idleSec >= 60 ? Math.round(t.idleSec / 60) + ' 分钟' : t.idleSec + ' 秒';
            closeTunnel(t.localPort, '空闲 ' + g + ' 无数据');
          }
          else if (now >= t.hardStopAt) closeTunnel(t.localPort, '达到最长存活时间');
        });
      }, 10000);
      if (idleTimer.unref) idleTimer.unref();
    }
    ctrl = http.createServer(function (req, res) {
      try { handle(req, res); } catch (e) { json(res, 500, { code: 500, message: e.message }); }
    });
    ctrl.once('error', function (e) {
      ctrl = null;
      ctrlError = '控制端口 ' + cfg.port + ' 无法监听：' + e.message;
      console.log('[proxy] ' + ctrlError);
      reject(new Error(ctrlError));
    });
    const want = Number(cfg.port) || DEFAULTS.port;
    ctrl.listen(want, '0.0.0.0', function () {
      boundPort = want;
      writeConfig();
      if (isBlockedPort(want)) console.log('[proxy] 警告：端口 ' + want + ' 在浏览器禁用名单里，浏览器访问会报 ERR_UNSAFE_PORT');
      ctrlError = '';
      console.log('[proxy] 动态端口代理已启动，控制端口 ' + want + '，端口池 ' + cfg.minPort + '-' + cfg.maxPort + '，空闲 ' + IDLE_SEC + ' 秒无数据自动释放');
      resolve(true);
    });
  });
}

// 只关控制端口，不动已经建立的隧道（改端口时用）
function stopControlOnly() {
  if (!ctrl) return;
  try { ctrl.close(); } catch (e) {}
  ctrl = null;
  boundPort = null;
}

// 修改控制端口：校验 → 落盘 → 重启控制口，新端口起不来则回滚旧端口
async function setPort(port) {
  const p = Number(port);
  if (!Number.isInteger(p) || p < 1024 || p > 65535) {
    throw new Error('控制端口需为 1024-65535 之间的整数');
  }
  readConfig();
  const old = Number(cfg.port) || DEFAULTS.port;
  if (p === old) return state();
  const wasRunning = !!ctrl;
  cfg.port = p;
  writeConfig();
  if (!wasRunning) return state();
  stopControlOnly();
  try {
    await start();
  } catch (e) {
    cfg.port = old;
    writeConfig();
    try { await start(); } catch (e2) {}
    throw new Error('控制端口 ' + p + ' 无法监听（可能已被占用），已恢复 ' + old);
  }
  console.log('[proxy] 控制端口已从 ' + old + ' 改为 ' + p);
  return state();
}

function stop() {
  Array.from(tunnels.keys()).forEach(function (p) { closeTunnel(p, '服务停止'); });
  if (ctrl) {
    try { ctrl.close(); } catch (e) {}
    ctrl = null;
  }
  boundPort = null;
  console.log('[proxy] 动态端口代理已停止');
}

async function setEnabled(on) {
  readConfig();
  cfg.enabled = !!on;
  writeConfig();
  if (cfg.enabled) {
    // 配置里的端口和实际监听的不一致时，先按配置重启控制口
    if (ctrl && boundPort && boundPort !== (Number(cfg.port) || DEFAULTS.port)) {
      stopControlOnly();
      await start();
    } else {
      await start();
    }
  } else {
    stop();
  }
  return state();
}

function state() {
  readConfig();
  const want = Number(cfg.port) || DEFAULTS.port;
  // 自愈：开关是开着的、控制口也在跑，但监听端口和配置不一致（改端口没生效），自动重启一次
  if (cfg.enabled && ctrl && boundPort && boundPort !== want && !healing) {
    healing = true;
    setTimeout(function () {
      console.log('[proxy] 控制端口配置为 ' + want + '，实际监听 ' + boundPort + '，自动重启控制口');
      stopControlOnly();
      start().catch(function (e) { ctrlError = e.message; })
        .then(function () { healing = false; });
    }, 0);
  }
  const active = [];
  tunnels.forEach(function (t) { active.push(tunnelView(t)); });
  const sevenDays = records.slice(-120).reverse();
  return {
    enabled: !!cfg.enabled,
    running: !!ctrl,
    error: ctrlError,
    boundPort: boundPort,
    portWarn: isBlockedPort(boundPort || cfg.port) ? ('端口 ' + (boundPort || cfg.port) + ' 被浏览器拦截（ERR_UNSAFE_PORT），请换 8666 这类端口') : '',
    config: { port: cfg.port, minPort: cfg.minPort, maxPort: cfg.maxPort, ttl: cfg.ttl, token: !!cfg.token },
    hosts: hostOfList(),
    active: active,
    records: sevenDays,
    recordKeepDays: RECORD_KEEP_DAYS
  };
}

// 端口自检：确认「配置的端口」是否真的在监听、本机能不能连上
function selfCheck() {
  return new Promise(function (resolve) {
    readConfig();
    const want = Number(cfg.port) || DEFAULTS.port;
    const live = boundPort;
    const base = {
      configPort: want,
      boundPort: live,
      running: !!ctrl,
      enabled: !!cfg.enabled,
      hosts: hostOfList(),
      dataDir: DIR
    };
    if (!ctrl || !live) {
      base.listening = false;
      base.local_ok = false;
      base.reason = '控制口没有在监听（开关是否开启？或启动失败）';
      base.portWarn = isBlockedPort(want) ? ('端口 ' + want + ' 被浏览器拦截（ERR_UNSAFE_PORT）') : '';
      return resolve(base);
    }
    const sock = net.createConnection({ host: '127.0.0.1', port: live });
    const done = function (ok, err) {
      try { sock.destroy(); } catch (e) {}
      base.listening = true;
      base.local_ok = ok;
      base.same = (live === want);
      if (!ok) base.reason = '本机连不上 127.0.0.1:' + live + (err ? '（' + err + '）' : '');
      else if (!base.same) base.reason = '实际监听 ' + live + '，配置是 ' + want + '，正在按配置重启';
      else base.reason = '';
      resolve(base);
    };
    sock.once('connect', function () { done(true); });
    sock.once('error', function (e) { done(false, e.code || e.message); });
    sock.setTimeout(1200, function () { done(false, 'timeout'); });
  });
}

// 端到端探测：从本机用「局域网 IP」连隧道端口，再发一个 HTTP 请求到目标，
// 一次区分开「隧道端口在局域网不可达（防火墙/AP 隔离）」和「端口通但目标没响应（EasyTier 子网代理没生效）」
function probe(targetRaw) {
  return new Promise(function (resolve) {
    readConfig();
    const parsed = targetRaw ? parseTarget(targetRaw) : null;
    if (targetRaw && !parsed) return resolve({ ok: false, stage: 'target', reason: '目标格式应为 IP[:端口]' });
    let last = null;
    tunnels.forEach(function (t) {
      if (parsed && t.host === parsed.host && t.port === parsed.port) last = t;
    });
    if (!last && !parsed) {
      if (records.length) {
        const r = records[records.length - 1];
        const q = parseTarget(String(r.target));
        if (q) tunnels.forEach(function (t) { if (t.host === q.host && t.port === q.port) last = t; });
        if (!last) parsed = q;
      }
    }
    const t = last;
    const targetName = t ? (t.host + ':' + t.port) : (parsed ? parsed.host + ':' + parsed.port : '');
    if (!t && !parsed) return resolve({ ok: false, stage: 'no-target', reason: '还没有可用的转发目标：先在浏览器访问一次 http://本机端口/目标IP' });
    const host = bestIp();
    const startProbe = function (tt) {
      const port = tt.localPort;
      let connected = false;
      const sock = net.createConnection({ host: host, port: port });
      let buf = '';
      const t0 = Date.now();
      const fin = function (ok, stage, reason) {
        try { sock.destroy(); } catch (e) {}
        const base = {
          ok: ok, stage: stage, reason: reason,
          target: tt.host + ':' + tt.port,
          via: host + ':' + port,
          lan_ok: connected,
          latency_ms: Date.now() - t0
        };
        if (buf) {
          const line = buf.split('\r\n')[0];
          base.http_status = line;
        }
        resolve(base);
      };
      sock.once('connect', function () {
        connected = true;
        sock.write('GET / HTTP/1.0\r\nHost: ' + tt.host + ':' + tt.port + '\r\nUser-Agent: meeko-probe\r\n\r\n');
      });
      sock.on('data', function (b) { buf += b.toString('latin1'); });
      sock.once('error', function (e) {
        if (!connected) return fin(false, 'lan', '局域网里连不上 ' + host + ':' + port + '（' + (e.code || e.message) + '），端口被防火墙拦住或不在同一网段');
        fin(false, 'target', '隧道端口通了，但目标 ' + tt.host + ':' + tt.port + ' 连接被断开（' + (e.code || e.message) + '）');
      });
      sock.once('close', function () {
        if (!buf && connected) fin(false, 'target', '隧道端口通了，但目标 ' + tt.host + ':' + tt.port + ' 没有任何响应（EasyTier 子网代理未生效或对端未开机）');
      });
      sock.setTimeout(5000, function () {
        if (!connected) fin(false, 'lan', '局域网里连不上 ' + host + ':' + port + '（超时）');
        else fin(false, 'target', '目标 ' + tt.host + ':' + tt.port + ' 5 秒内没有返回任何内容（对端网站未响应 / 子网代理没生效）');
      });
      sock.on('data', function () {
        if (buf && buf.length > 8) {
          const m = buf.match(/HTTP\/1\.[01] (\d{3}.*)/);
          if (m && m[1].charAt(0) !== '5') fin(true, 'http', '');
        }
      });
    };
    if (t) return startProbe(t);
    createTunnel(targetRaw || (parsed.host + ':' + parsed.port), '60').then(function (r) {
      startProbe(r.tunnel);
    }).catch(function (e) {
      resolve({ ok: false, stage: 'tunnel', reason: '创建临时隧道失败：' + e.message });
    });
  });
}

function bootStart() {
  readConfig();
  loadRecords();
  if (cfg.enabled) return start().catch(function (e) { ctrlError = e.message; return false; });
  return Promise.resolve(false);
}

module.exports = { state: state, setEnabled: setEnabled, setPort: setPort, selfCheck: selfCheck, probe: probe, bootStart: bootStart, stop: stop, pruneRecords: pruneRecords };
