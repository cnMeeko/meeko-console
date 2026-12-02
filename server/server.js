'use strict';

// SSL 证书管理控制台独立后端（零依赖，仅使用 Node 内置模块）

const http = require('http');
const net = require('net');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { spawn, spawnSync } = require('child_process');
const ddns = require('./ddns');
const backup = require('./backup');
const nps = require('./nps');
const npc = require('./npc');
const logs = require('./logs');
const proxy = require('./proxy');

// 所有功能的 console 输出同时按天落盘到 <DATA_DIR>/logs/<功能>-YYYY-MM-DD.log（保留 3 天）
const rawLog = console.log.bind(console);
const rawErr = console.error.bind(console);
console.log = function () {
  const text = Array.prototype.map.call(arguments, function (a) { return a instanceof Error ? a.stack : String(a); }).join(' ');
  rawLog(text);
  logs.write(text);
};
console.error = function () {
  const text = Array.prototype.map.call(arguments, function (a) { return a instanceof Error ? a.stack : String(a); }).join(' ');
  rawErr(text);
  logs.write('[error] ' + text);
};

const PORT = Number(process.env.PORT || 9600);
const HOST = process.env.HOST || '127.0.0.1';
const DATA_DIR = process.env.DATA_DIR || '/data';
const CADDY_DATA = process.env.CADDY_DATA || '/caddy-data';
const CADDY_SNIPPET = process.env.CADDY_SNIPPET || '/etc/caddy/domains.caddy';
const CADDYFILE = process.env.CADDYFILE || '/etc/caddy/Caddyfile';
const STATIC_DIR = process.env.STATIC_DIR || '/app/admin';
const INIT_USER = process.env.CONSOLE_USER || 'admin';
const INIT_PASS = process.env.CONSOLE_PASS || 'admin';

const API_PREFIX = '/api/ssl-console';
const TOKEN_TTL = 7 * 24 * 60 * 60 * 1000;
// 镜像角色标识：本镜像自带 Caddy / EasyTier / NPS 服务端，是"装在服务器上"的版本
const EDITION = process.env.MEEKO_EDITION || 'server';
const VERSION = process.env.VERSION || '0.3.0';
const ACCOUNT_FILE = path.join(DATA_DIR, 'account.json');
const DOMAINS_FILE = path.join(DATA_DIR, 'domains.json');

// token -> { username, expires }
const sessions = new Map();

fs.mkdirSync(DATA_DIR, { recursive: true });

/* ------------------------------ 账号 ------------------------------ */

function hashPassword(password, salt) {
  return crypto.scryptSync(String(password), salt, 64).toString('hex');
}

function readAccount() {
  try {
    const acc = JSON.parse(fs.readFileSync(ACCOUNT_FILE, 'utf8'));
    if (acc && acc.username && acc.salt && acc.hash) return acc;
  } catch (e) { /* 首次运行 */ }
  const salt = crypto.randomBytes(16).toString('hex');
  const acc = { username: INIT_USER, salt: salt, hash: hashPassword(INIT_PASS, salt) };
  fs.writeFileSync(ACCOUNT_FILE, JSON.stringify(acc, null, 2));
  return acc;
}

function checkPassword(acc, password) {
  const got = Buffer.from(hashPassword(password, acc.salt), 'hex');
  const want = Buffer.from(acc.hash, 'hex');
  return got.length === want.length && crypto.timingSafeEqual(got, want);
}

/* ------------------------------ 域名 ------------------------------ */

function normalizeDomain(value) {
  return String(value || '').trim().toLowerCase().replace(/\.$/, '');
}

function validDomain(domain) {
  return /^(?=.{1,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,}$/i.test(domain);
}

function validUpstream(upstream) {
  return upstream.length <= 200 && /^[a-z0-9._:\-\[\]\/]+$/i.test(upstream);
}

// host 网络模式下容器与宿主机共用回环地址，127.0.0.1 / localhost 直接就是宿主机本身，
// 不需要再改写；同时把历史配置里的 host.docker.internal（旧桥接模式写法）纠正回来
function normalizeUpstream(value) {
  const upstream = String(value || '').trim();
  if (!upstream) return '';
  const m = upstream.match(/^(?:https?:\/\/)?(127\.0\.0\.1|localhost|host\.docker\.internal|host-gateway)(:\d+)?(\/.*)?$/i);
  if (m) return '127.0.0.1' + (m[2] || '') + (m[3] || '');
  return upstream;
}

function readDomains() {
  try {
    const list = JSON.parse(fs.readFileSync(DOMAINS_FILE, 'utf8'));
    return Array.isArray(list) ? list : [];
  } catch (e) {
    return [];
  }
}

function writeDomains(list) {
  fs.writeFileSync(DOMAINS_FILE, JSON.stringify(list, null, 2));
}

// 主配置文件里已有的站点域名（避免重复定义）
function reservedDomains() {
  const reserved = new Set();
  let text = '';
  try {
    text = fs.readFileSync(CADDYFILE, 'utf8');
  } catch (e) {
    return reserved;
  }
  text.split(/\r?\n/).forEach(function (line) {
    const m = line.match(/^\s*([^\s#{][^\s{]*)\s*\{/);
    if (m && m[1].indexOf('.') > 0 && m[1].indexOf(':') < 0) reserved.add(m[1].toLowerCase());
  });
  return reserved;
}

function writeSnippet(list) {
  const lines = ['# 由 SSL 证书管理控制台自动生成，请勿手工修改', ''];
  list.forEach(function (item) {
    const remark = String(item.remark || '').replace(/\r?\n/g, ' ');
    lines.push('# ' + item.domain + (remark ? ' - ' + remark : ''));
    lines.push(item.domain + ' {');
    lines.push('\ttls {');
    lines.push('\t\tissuer acme {');
    lines.push('\t\t\tdisable_http_challenge');
    lines.push('\t\t}');
    lines.push('\t}');
    lines.push('\tencode gzip');
    lines.push(item.upstream ? '\treverse_proxy ' + normalizeUpstream(item.upstream) : '\trespond "It works" 200');
    lines.push('}');
    lines.push('');
  });

  // 显式的 HTTP->HTTPS 跳转站点：只在勾选了重定向的域名上生成，
  // 未勾选时不会监听 80 端口（沿用 Caddyfile 全局的 auto_https disable_redirects）
  const redirects = list.filter(function (item) { return item.redirectHttp; });
  if (redirects.length) {
    redirects.forEach(function (item) {
      lines.push('# ' + item.domain + ' - HTTP 重定向到 HTTPS');
      lines.push('http://' + item.domain + ' {');
      lines.push('\tredir https://' + item.domain + '{uri} permanent');
      lines.push('}');
      lines.push('');
    });
  }

  fs.writeFileSync(CADDY_SNIPPET, lines.join('\n'));
}

// 立即重载 Caddy，把配置错误（如 80 端口被占用）直接反馈给面板；
// 失败时不影响已写入的配置，entrypoint 里的轮询 reloader 仍会兜底重试
function reloadCaddy() {
  return new Promise(function (resolve) {
    const cmd = process.env.CADDY_BIN || 'caddy';
    let proc;
    try {
      proc = spawn(cmd, ['reload', '--config', CADDYFILE, '--adapter', 'caddyfile', '--address', '127.0.0.1:2019'],
        { stdio: ['ignore', 'pipe', 'pipe'] });
    } catch (e) {
      return resolve({ ok: false, skipped: true, message: '' });
    }
    let out = '';
    // 兜底超时：避免 caddy 卡住时面板请求一直挂着
    const timer = setTimeout(function () {
      try { proc.kill('SIGKILL'); } catch (e) { /* 忽略 */ }
      resolve({ ok: false, skipped: false, message: 'caddy reload 超时（8 秒无响应）' });
    }, 8000);
    proc.stdout.on('data', function (chunk) { out += chunk; });
    proc.stderr.on('data', function (chunk) { out += chunk; });
    proc.once('error', function () {
      clearTimeout(timer);
      resolve({ ok: false, skipped: true, message: '' });
    });
    proc.once('close', function (code) {
      clearTimeout(timer);
      resolve({ ok: code === 0, skipped: false, message: out.trim().slice(0, 400) });
    });
  });
}

// 域名变更后统一写盘 + 重载，返回给前端的附加信息
async function applyDomains(list) {
  writeDomains(list);
  writeSnippet(list);
  const reload = await reloadCaddy();
  return { domains: list.map(decorate), reload: reload };
}

function formatDate(date) {
  const pad = function (n) { return String(n).padStart(2, '0'); };
  return date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate())
    + ' ' + pad(date.getHours()) + ':' + pad(date.getMinutes());
}

function certStatus(domain) {
  const base = path.join(CADDY_DATA, 'caddy', 'certificates');
  let dirs = [];
  try {
    dirs = fs.readdirSync(base);
  } catch (e) {
    return { status: 'pending', notAfter: null, daysLeft: null };
  }
  let file = null;
  for (let i = 0; i < dirs.length; i++) {
    if (dirs[i].indexOf('acme') !== 0) continue;
    const candidate = path.join(base, dirs[i], domain, domain + '.crt');
    if (fs.existsSync(candidate)) { file = candidate; break; }
  }
  if (!file) return { status: 'pending', notAfter: null, daysLeft: null };
  try {
    const cert = new crypto.X509Certificate(fs.readFileSync(file));
    const expires = new Date(cert.validTo);
    const daysLeft = Math.ceil((expires.getTime() - Date.now()) / 86400000);
    return {
      status: daysLeft > 0 ? 'valid' : 'expired',
      notAfter: formatDate(expires),
      daysLeft: daysLeft
    };
  } catch (e) {
    return { status: 'error', notAfter: null, daysLeft: null };
  }
}

function decorate(item) {
  const st = certStatus(item.domain);
  return {
    domain: item.domain,
    remark: item.remark || '',
    upstream: item.upstream || '',
    redirectHttp: !!item.redirectHttp,
    status: st.status,
    notAfter: st.notAfter,
    daysLeft: st.daysLeft
  };
}

/* ------------------------------ HTTP ------------------------------ */

function send(res, code, data) {
  const body = JSON.stringify(data == null ? {} : data);
  res.writeHead(code, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store'
  });
  res.end(body);
}

function readBody(req) {
  return new Promise(function (resolve, reject) {
    let size = 0;
    const chunks = [];
    req.on('data', function (chunk) {
      size += chunk.length;
      if (size > 65536) {
        reject(new Error('请求内容过大'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', function () {
      if (!chunks.length) return resolve({});
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      } catch (e) {
        reject(new Error('请求格式错误'));
      }
    });
    req.on('error', reject);
  });
}

function readRawBody(req, maxSize) {
  maxSize = maxSize || 20 * 1024 * 1024;
  return new Promise(function (resolve, reject) {
    let size = 0;
    const chunks = [];
    req.on('data', function (chunk) {
      size += chunk.length;
      if (size > maxSize) {
        reject(new Error('文件过大（上限 ' + Math.floor(maxSize / 1024 / 1024) + 'MB）'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', function () { resolve(Buffer.concat(chunks)); });
    req.on('error', reject);
  });
}

function tokenFrom(req) {
  const header = req.headers['authorization'] || '';
  const m = header.match(/^Bearer\s+(.+)$/i);
  return m ? m[1] : '';
}

function currentUser(req) {
  const token = tokenFrom(req);
  if (!token) return null;
  const session = sessions.get(token);
  if (!session) return null;
  if (session.expires < Date.now()) {
    sessions.delete(token);
    return null;
  }
  return session.username;
}

function domainPayload(body) {
  return {
    domain: normalizeDomain(body.domain),
    remark: String(body.remark || '').trim(),
    upstream: normalizeUpstream(body.upstream),
    redirectHttp: !!body.redirectHttp
  };
}

async function handle(req, res, route, url) {
  if (route === '/health' && req.method === 'GET') return send(res, 200, { ok: true, edition: EDITION, version: VERSION });

  if (route === '/login' && req.method === 'POST') {
    const body = await readBody(req);
    const acc = readAccount();
    const username = String(body.username || '').trim();
    if (username !== acc.username || !checkPassword(acc, String(body.password || ''))) {
      return send(res, 401, { message: '用户名或密码错误' });
    }
    const token = crypto.randomBytes(24).toString('hex');
    sessions.set(token, { username: acc.username, expires: Date.now() + TOKEN_TTL });
    res.setHeader('Set-Cookie', 'ssl_console=' + token + '; Path=/; HttpOnly; SameSite=Lax; Max-Age=' + Math.floor(TOKEN_TTL / 1000));
    return send(res, 200, { token: token, username: acc.username, edition: EDITION, version: VERSION });
  }

  const username = currentUser(req);
  if (!username) return send(res, 401, { message: '未登录或登录已失效' });

  if (route === '/logout' && req.method === 'POST') {
    sessions.delete(tokenFrom(req));
    res.setHeader('Set-Cookie', 'ssl_console=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0');
    return send(res, 200, { ok: true });
  }

  if (route === '/auth' && req.method === 'GET') {
    return send(res, 200, { username: username, edition: EDITION, version: VERSION });
  }

  if (route === '/ddns/providers' && req.method === 'GET') {
    return send(res, 200, { providers: ddns.providers(), interval: ddns.intervalSeconds });
  }

  if (route === '/ddns/config' && req.method === 'GET') {
    return send(res, 200, Object.assign({}, ddns.config(), { interval: ddns.intervalSeconds }));
  }

  if (route === '/ddns/config' && req.method === 'PUT') {
    const body = await readBody(req);
    try {
      ddns.save(body);
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
    return send(res, 200, Object.assign({}, ddns.config(), { interval: ddns.intervalSeconds }));
  }

  if (route === '/ddns/run' && req.method === 'POST') {
    const body = await readBody(req);
    try {
      await ddns.runAll(typeof body.groupId === 'string' ? body.groupId : '');
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
    const cfg = ddns.config();
    return send(res, 200, { tasks: cfg.tasks, groups: cfg.groups });
  }

  if (route === '/ddns/logs' && req.method === 'GET') {
    return send(res, 200, { logs: ddns.getLogs() });
  }

  if (route === '/easytier' && req.method === 'GET') {
    return send(res, 200, etState());
  }

  if (route === '/easytier/peers' && req.method === 'GET') {
    return send(res, 200, etPeers());
  }

  // 动态端口代理（自动转发）：只有开关，其余用默认值
  if (route === '/easytier/proxy' && req.method === 'GET') {
    return send(res, 200, proxy.state());
  }

  if (route === '/easytier/proxy/probe' && req.method === 'GET') {
    try {
      const u = new URL(req.url, 'http://127.0.0.1');
      return send(res, 200, await proxy.probe(u.searchParams.get('target') || ''));
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
  }

  if (route === '/easytier/proxy/selfcheck' && req.method === 'GET') {
    try {
      return send(res, 200, await proxy.selfCheck());
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
  }

  if (route === '/easytier/proxy' && req.method === 'PUT') {
    const body = await readBody(req);
    try {
      if (body.port !== undefined && body.port !== null && body.port !== '') await proxy.setPort(body.port);
      const st = body.enabled === undefined ? proxy.state() : await proxy.setEnabled(!!body.enabled);
      return send(res, 200, st);
    } catch (e) {
      return send(res, 500, { message: e.message, proxy: proxy.state() });
    }
  }

  if (route === '/easytier' && req.method === 'PUT') {
    const body = await readBody(req);
    const cfg = normalizeEt(body);
    const invalid = validateEt(cfg);
    if (invalid) return send(res, 400, { message: invalid });
    cfg.enabled = true;
    writeEtConfig(cfg);
    try {
      await startEt(cfg);
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
    return send(res, 200, etState());
  }

  if (route === '/easytier/action' && req.method === 'POST') {
    const body = await readBody(req);
    const cfg = readEtConfig();
    if (body.action === 'stop') {
      cfg.enabled = false;
      writeEtConfig(cfg);
      await stopEt();
    } else if (body.action === 'start' || body.action === 'restart') {
      const invalid = validateEt(cfg);
      if (invalid) return send(res, 400, { message: invalid });
      cfg.enabled = true;
      writeEtConfig(cfg);
      try {
        await startEt(cfg);
      } catch (e) {
        return send(res, 500, { message: e.message });
      }
    } else {
      return send(res, 400, { message: '未知操作' });
    }
    return send(res, 200, etState());
  }

  if (route === '/npc' && req.method === 'GET') {
    return send(res, 200, npc.state());
  }

  if (route === '/npc' && req.method === 'PUT') {
    const body = await readBody(req);
    const cfg = npc.normalize(body);
    const invalid = npc.validate(cfg);
    if (invalid) return send(res, 400, { message: invalid });
    cfg.enabled = true;
    npc.writeConfig(cfg);
    try {
      await npc.start(cfg);
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
    return send(res, 200, npc.state());
  }

  if (route === '/npc/action' && req.method === 'POST') {
    const body = await readBody(req);
    const cfg = npc.readConfig();
    if (body.action === 'stop') {
      cfg.enabled = false;
      npc.writeConfig(cfg);
      await npc.stop();
    } else if (body.action === 'start' || body.action === 'restart') {
      const invalid = npc.validate(cfg);
      if (invalid) return send(res, 400, { message: invalid });
      cfg.enabled = true;
      npc.writeConfig(cfg);
      try {
        await npc.start(cfg);
      } catch (e) {
        return send(res, 500, { message: e.message });
      }
    } else {
      return send(res, 400, { message: '未知操作' });
    }
    return send(res, 200, npc.state());
  }

  if (route === '/domains' && req.method === 'GET') {
    return send(res, 200, { domains: readDomains().map(decorate) });
  }

  if (route === '/domains' && req.method === 'POST') {
    const body = await readBody(req);
    const item = domainPayload(body);
    if (!validDomain(item.domain)) return send(res, 400, { message: '域名格式不正确' });
    if (item.upstream && !validUpstream(item.upstream)) return send(res, 400, { message: '反代地址格式不正确' });
    const list = readDomains();
    if (list.some(function (i) { return i.domain === item.domain; }) || reservedDomains().has(item.domain)) {
      return send(res, 400, { message: '该域名已存在' });
    }
    list.push(item);
    return send(res, 200, await applyDomains(list));
  }

  if (route === '/domains' && req.method === 'PUT') {
    const body = await readBody(req);
    const item = domainPayload(body);
    if (!validDomain(item.domain)) return send(res, 400, { message: '域名格式不正确' });
    if (item.upstream && !validUpstream(item.upstream)) return send(res, 400, { message: '反代地址格式不正确' });
    const list = readDomains();
    const original = normalizeDomain(body.originalDomain);
    const index = list.findIndex(function (i) { return i.domain === original; });
    if (index < 0) return send(res, 404, { message: '域名不存在' });
    const duplicated = list.some(function (i, n) { return n !== index && i.domain === item.domain; });
    if (duplicated) return send(res, 400, { message: '该域名已存在' });
    if (item.domain !== original && reservedDomains().has(item.domain)) {
      return send(res, 400, { message: '该域名已被主配置占用' });
    }
    list[index] = item;
    return send(res, 200, await applyDomains(list));
  }

  if (route === '/domains' && req.method === 'DELETE') {
    const domain = normalizeDomain(url.searchParams.get('domain'));
    if (!domain) return send(res, 400, { message: '缺少域名参数' });
    const list = readDomains();
    const next = list.filter(function (i) { return i.domain !== domain; });
    if (next.length === list.length) return send(res, 404, { message: '域名不存在' });
    return send(res, 200, await applyDomains(next));
  }

  if (route === '/account' && req.method === 'PUT') {
    const body = await readBody(req);
    const acc = readAccount();
    if (!checkPassword(acc, String(body.currentPassword || ''))) {
      return send(res, 400, { message: '当前密码不正确' });
    }
    const nextUser = String(body.username || '').trim() || acc.username;
    const newPassword = String(body.newPassword || '');
    if (newPassword && newPassword.length < 4) return send(res, 400, { message: '新密码至少 4 位' });
    let next;
    if (newPassword) {
      const salt = crypto.randomBytes(16).toString('hex');
      next = { username: nextUser, salt: salt, hash: hashPassword(newPassword, salt) };
    } else {
      next = { username: nextUser, salt: acc.salt, hash: acc.hash };
    }
    fs.writeFileSync(ACCOUNT_FILE, JSON.stringify(next, null, 2));
    sessions.clear();
    return send(res, 200, { username: nextUser });
  }

  /* ------------------------------ NPS ------------------------------ */

  if (route === '/nps' && req.method === 'GET') {
    return send(res, 200, nps.state());
  }

  // 客户端在线 / 离线：实时向 NPS 管理接口取值
  if (route === '/nps/online' && req.method === 'GET') {
    try {
      return send(res, 200, await nps.online());
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
  }

  if (route === '/nps/config' && req.method === 'PUT') {
    const body = await readBody(req);
    try {
      return send(res, 200, await nps.saveConfig(body));
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
  }

  if (route === '/nps/action' && req.method === 'POST') {
    const body = await readBody(req);
    try {
      if (body.action === 'stop') {
        await nps.stop();
      } else if (body.action === 'start' || body.action === 'restart') {
        await nps.restart();
      } else {
        return send(res, 400, { message: '未知操作' });
      }
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
    return send(res, 200, nps.state());
  }

  if (route === '/nps/clients' && req.method === 'POST') {
    const body = await readBody(req);
    try {
      return send(res, 200, await nps.addClients(body.items || body));
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
  }

  if (route === '/nps/clients' && req.method === 'PUT') {
    const body = await readBody(req);
    try {
      return send(res, 200, await nps.updateClient(body));
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
  }

  if (route === '/nps/clients' && req.method === 'DELETE') {
    try {
      return send(res, 200, await nps.deleteClient(url.searchParams.get('id')));
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
  }

  if (route === '/nps/tunnels' && req.method === 'POST') {
    const body = await readBody(req);
    try {
      const r = await nps.addTunnels(body);
      return send(res, 200, r);
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
  }

  if (route === '/nps/tunnels' && req.method === 'PUT') {
    const body = await readBody(req);
    try {
      return send(res, 200, await nps.updateTunnels(body));
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
  }

  if (route === '/nps/tunnels' && req.method === 'DELETE') {
    try {
      return send(res, 200, await nps.deleteTunnels(url.searchParams.get('ids') || url.searchParams.get('id')));
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
  }

  /* ------------------------------ 备份 ------------------------------ */

  if (route === '/backup/config' && req.method === 'GET') {
    return send(res, 200, backup.publicQiniuConfig());
  }

  if (route === '/backup/config' && req.method === 'PUT') {
    const body = await readBody(req);
    try {
      backup.saveQiniuConfig(body);
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
    return send(res, 200, backup.publicQiniuConfig());
  }

  if (route === '/backup/export' && req.method === 'GET') {
    const buf = backup.createBackupBuffer();
    const name = backup.backupFileName();
    res.writeHead(200, {
      'Content-Type': 'application/gzip',
      'Content-Disposition': 'attachment; filename="' + name + '"',
      'Content-Length': buf.length
    });
    return res.end(buf);
  }

  if (route === '/backup/import' && req.method === 'POST') {
    const buf = await readRawBody(req, 20 * 1024 * 1024);
    try {
      const result = backup.restoreBackupBuffer(buf);
      await nps.reload().catch(function () {});
      return send(res, 200, { meta: result.meta, restoredFiles: result.restoredFiles });
    } catch (e) {
      return send(res, 400, { message: e.message });
    }
  }

  if (route === '/backup/qiniu/upload' && req.method === 'POST') {
    try {
      const buf = backup.createBackupBuffer();
      const prefix = (backup.publicQiniuConfig().prefix) || 'ssl-console-backup/';
      const key = prefix + backup.backupFileName();
      const r = await backup.uploadToQiniu(buf, key);
      return send(res, 200, { key: r.key, size: r.size });
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
  }

  if (route === '/backup/qiniu/list' && req.method === 'GET') {
    try {
      const items = await backup.listQiniu();
      return send(res, 200, { items: items });
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
  }

  if (route === '/backup/qiniu/restore' && req.method === 'POST') {
    const body = await readBody(req);
    const key = String(body.key || '').trim();
    if (!key) return send(res, 400, { message: '缺少备份文件名' });
    try {
      const result = await backup.restoreFromQiniu(key);
      await nps.reload().catch(function () {});
      return send(res, 200, { meta: result.meta, restoredFiles: result.restoredFiles });
    } catch (e) {
      return send(res, 500, { message: e.message });
    }
  }

  return send(res, 404, { message: '接口不存在' });
}

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.svg': 'image/svg+xml',
  '.ico': 'image/x-icon',
  '.json': 'application/json; charset=utf-8'
};

function serveStatic(req, res, url) {
  let rel = decodeURIComponent(url.pathname);
  if (rel === '/') rel = '/index.html';
  const root = path.resolve(STATIC_DIR);
  const file = path.resolve(path.join(root, rel));
  if (file.indexOf(root + path.sep) !== 0 && file !== root) {
    res.writeHead(403);
    return res.end('Forbidden');
  }
  fs.readFile(file, function (err, data) {
    if (err) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
      return res.end('Not Found');
    }
    res.writeHead(200, {
      'Content-Type': MIME[path.extname(file).toLowerCase()] || 'application/octet-stream',
      'Cache-Control': 'no-cache'
    });
    res.end(req.method === 'HEAD' ? undefined : data);
  });
}

/* ----------------------------- EasyTier ----------------------------- */

const ET_DIR = path.join(DATA_DIR, 'easytier');
const ET_CONFIG_FILE = path.join(ET_DIR, 'config.json');
// 允许通过环境变量指向自带二进制（飞牛包是 $APP_ROOT/bin/easytier-core）
const ET_BIN = process.env.ET_CORE_BIN || 'easytier-core';
const ET_DEFAULTS = {
  enabled: false,
  hostname: '',
  networkName: '',
  networkSecret: '',
  ipv4: '',
  listeners: '11010',
  peers: [],
  proxyNetworks: '',
  exitNodes: '',
  portForward: [],
  socks5: '',
  mtu: '',
  compression: 'none',
  defaultProtocol: '',
  privateMode: true,
  noTun: false,
  disableP2p: false,
  latencyFirst: false,
  multiThread: false,
  quicProxy: false,
  kcpProxy: false,
  disableEncryption: false,
  disableIpv6: false,
  disableUpnp: false,
  proxyForwardBySystem: false,
  noListener: false,
  enableExitNode: false,
  acceptDns: false
};

let etProc = null;
let etStartedAt = 0;
let etLogs = [];
let etManualStop = false;
let etRestartTimer = null;
let etRestartCount = 0;
let etLastExit = '';
let etPidFilePid = 0;
let etBlockReason = '';
const ET_RESTART_MAX = 6;
const etPartial = { stdout: '', stderr: '' };

// rpc 门户：固定回环，端口可能被上一次残留进程占着，必要时自动换一个
let etRpcPortal = process.env.ET_RPC_PORTAL || '127.0.0.1:15888';
const ET_PID_FILE = path.join(ET_DIR, 'core.pid');

// 缓存 easytier-core 的内核版本，避免每次刷新状态都 fork 进程
let etVersionCache = null;

function etVersion() {
  if (etVersionCache !== null) return etVersionCache;
  let raw = '';
  ['--version', '-V'].some(function (flag) {
    const r = spawnSync(ET_BIN, [flag], { encoding: 'utf8', timeout: 3000 });
    if (r && r.error) return false;
    raw = String((r && (r.stdout || r.stderr)) || '').trim();
    return !!raw;
  });
  const m = raw.match(/v?\d+\.\d+\.\d+(?:[-+][0-9A-Za-z.\-]+)?/);
  etVersionCache = m ? m[0] : '';
  return etVersionCache;
}

function etLog(line) {
  const text = String(line).replace(/\s+$/, '');
  if (!text) return;
  etLogs.push(text);
  if (etLogs.length > 500) etLogs.shift();
  console.log('[easytier] ' + text);
}

function readEtConfig() {
  try {
    const raw = JSON.parse(fs.readFileSync(ET_CONFIG_FILE, 'utf8'));
    const cfg = Object.assign({}, ET_DEFAULTS, raw);
    // 兼容旧配置：peers / portForward 曾经是逗号分隔字符串
    cfg.peers = etList(cfg.peers);
    cfg.portForward = etList(cfg.portForward, /\n/);
    return cfg;
  } catch (e) {
    return Object.assign({}, ET_DEFAULTS);
  }
}

function writeEtConfig(cfg) {
  fs.mkdirSync(ET_DIR, { recursive: true });
  fs.writeFileSync(ET_CONFIG_FILE, JSON.stringify(cfg, null, 2), { mode: 0o600 });
  try { fs.chmodSync(ET_CONFIG_FILE, 0o600); } catch (e) {}
}

function etList(value, sep) {
  // 兼容数组与旧版逗号/空格分隔字符串
  if (Array.isArray(value)) {
    return value.map(function (v) { return String(v == null ? '' : v).trim(); }).filter(Boolean);
  }
  return String(value == null ? '' : value).split(sep || /[,\s]+/).map(function (v) { return v.trim(); }).filter(Boolean);
}

function etBool(value, dflt) {
  if (value === undefined || value === null || value === '') return !!dflt;
  if (typeof value === 'boolean') return value;
  if (typeof value === 'number') return value !== 0;
  const s = String(value).trim().toLowerCase();
  return !(s === 'false' || s === '0' || s === 'off' || s === 'no');
}

function normalizeEt(body) {
  return {
    hostname: String(body.hostname || '').trim().slice(0, 64),
    networkName: String(body.networkName || '').trim().slice(0, 64),
    networkSecret: String(body.networkSecret || '').trim().slice(0, 128),
    ipv4: String(body.ipv4 || '').trim(),
    listeners: (etList(body.listeners).join(',') || '11010'),
    // 初始节点：支持数组或字符串，逐条保留
    peers: etList(body.peers).slice(0, 32),
    proxyNetworks: String(body.proxyNetworks || '').trim(),
    exitNodes: etList(body.exitNodes).join(','),
    portForward: etList(body.portForward, /\n/).slice(0, 32),
    socks5: String(body.socks5 || '').trim(),
    mtu: String(body.mtu || '').trim(),
    compression: ['none', 'zstd'].indexOf(String(body.compression || '').trim()) >= 0 ? String(body.compression).trim() : 'none',
    defaultProtocol: String(body.defaultProtocol || '').trim(),
    privateMode: etBool(body.privateMode, true),
    noTun: etBool(body.noTun, false),
    disableP2p: etBool(body.disableP2p, false),
    latencyFirst: etBool(body.latencyFirst, false),
    multiThread: etBool(body.multiThread, false),
    quicProxy: etBool(body.quicProxy, false),
    kcpProxy: etBool(body.kcpProxy, false),
    disableEncryption: etBool(body.disableEncryption, false),
    disableIpv6: etBool(body.disableIpv6, false),
    disableUpnp: etBool(body.disableUpnp, false),
    proxyForwardBySystem: etBool(body.proxyForwardBySystem, false),
    noListener: etBool(body.noListener, false),
    enableExitNode: etBool(body.enableExitNode, false),
    acceptDns: etBool(body.acceptDns, false)
  };
}

const ET_TOKEN = /^[a-zA-Z0-9:+._\-\/\[\]@%]+$/;

function validateEt(cfg) {
  if (!cfg.networkName) return '请填写网络名称';
  if (!cfg.networkSecret) return '请填写网络密码';
  if (cfg.ipv4 && !/^(\d{1,3}\.){3}\d{1,3}(\/\d{1,2})?$/.test(cfg.ipv4)) return '虚拟 IP 格式不正确';
  const listeners = String(cfg.listeners).split(/[,\s]+/).filter(Boolean);
  if (!cfg.noListener && listeners.length === 0) return '请填写监听地址（或勾选“不监听端口”）';
  if (listeners.some(function (v) { return !ET_TOKEN.test(v); })) return '监听地址格式不正确';
  if ((cfg.peers || []).some(function (v) { return !ET_TOKEN.test(v); })) return '初始节点地址格式不正确';
  if (cfg.proxyNetworks && !/^[0-9a-zA-Z.:\/\->]+$/.test(cfg.proxyNetworks)) return '子网代理格式不正确，例如 192.168.1.0/24';
  if (cfg.exitNodes && String(cfg.exitNodes).split(',').some(function (v) { return !ET_TOKEN.test(v); })) return '出口节点地址格式不正确';
  const badPf = (cfg.portForward || []).filter(function (v) {
    return !/^(tcp|udp):\/\/[^\/]+\/[^\s]+$/i.test(v);
  });
  if (badPf.length) return '端口转发格式不正确：' + badPf[0] + '（示例 udp://0.0.0.0:12345/10.126.126.1:23456）';
  if (cfg.socks5 && !/^\d{1,5}$/.test(cfg.socks5)) return 'SOCKS5 端口必须是数字';
  if (cfg.mtu && !/^\d{3,5}$/.test(cfg.mtu)) return 'MTU 必须是数字（如 1380）';
  return '';
}

function etArgs(cfg) {
  const args = [
    '--hostname', cfg.hostname || 'meeko-console',
    '--network-name', cfg.networkName,
    '--network-secret', cfg.networkSecret,
    '--private-mode', cfg.privateMode ? 'true' : 'false',
    // 固定 rpc 门户，面板用 easytier-cli 连它读已连接节点
    '--rpc-portal', etRpcPortal
  ];
  if (cfg.ipv4) {
    args.push('--ipv4', cfg.ipv4);
  } else if (!cfg.noTun) {
    // 不填虚拟 IP 时由服务端 DHCP 自动分配（需要 TUN，no-tun 情况下跳过）
    args.push('--dhcp', 'true');
  }

  const listeners = String(cfg.listeners || '').split(/[,\s]+/).filter(Boolean);
  if (cfg.noListener) {
    args.push('--no-listener');
  } else if (listeners.length) {
    args.push('--listeners');
    listeners.forEach(function (v) { args.push(v); });
  }

  const peers = (cfg.peers || []).filter(Boolean).map(function (v) {
    // easytier-core 要求带协议前缀，纯 host:port 会被当成相对 URL 解析失败
    return /^[a-zA-Z]+:\/\//.test(v) ? v : (cfg.defaultProtocol || 'tcp') + '://' + v.replace(/^[a-zA-Z]+:/, '');
  });
  if (peers.length) {
    args.push('--peers');
    peers.forEach(function (v) { args.push(v); });
  }

  if (cfg.proxyNetworks) args.push('--proxy-networks', cfg.proxyNetworks);

  const exitNodes = String(cfg.exitNodes || '').split(',').filter(Boolean);
  if (exitNodes.length) {
    args.push('--exit-nodes');
    exitNodes.forEach(function (v) { args.push(v); });
  }

  const portForward = (cfg.portForward || []).filter(Boolean);
  if (portForward.length) {
    args.push('--port-forward');
    portForward.forEach(function (v) { args.push(v); });
  }

  if (cfg.socks5) args.push('--socks5', cfg.socks5);
  if (cfg.mtu) args.push('--mtu', cfg.mtu);
  if (cfg.compression && cfg.compression !== 'none') args.push('--compression', cfg.compression);
  if (cfg.defaultProtocol) args.push('--default-protocol', cfg.defaultProtocol);

  // 功能开关：显式传 true/false，避免不同版本的默认值差异
  const toggles = [
    ['noTun', '--no-tun'],
    ['disableP2p', '--disable-p2p'],
    ['latencyFirst', '--latency-first'],
    ['multiThread', '--multi-thread'],
    ['quicProxy', '--enable-quic-proxy'],
    ['kcpProxy', '--enable-kcp-proxy'],
    ['disableEncryption', '--disable-encryption'],
    ['disableIpv6', '--disable-ipv6'],
    ['disableUpnp', '--disable-upnp'],
    ['proxyForwardBySystem', '--proxy-forward-by-system'],
    ['enableExitNode', '--enable-exit-node'],
    ['acceptDns', '--accept-dns']
  ];
  toggles.forEach(function (item) {
    if (cfg[item[0]]) args.push(item[1], 'true');
  });

  return args;
}

function etState() {
  const cfg = readEtConfig();
  return {
    config: cfg,
    version: etVersion(),
    status: {
      running: !!etProc,
      pid: etProc ? etProc.pid : 0,
      startedAt: etStartedAt || null,
      uptime: etStartedAt ? Math.floor((Date.now() - etStartedAt) / 1000) : 0,
      rpcPortal: etRpcPortal,
      restarts: etRestartCount,
      lastExit: etLastExit,
      blocker: etBlockReason,
      listenPorts: etListenPorts(cfg),
      autoRestart: !etManualStop && !!cfg.enabled
    },
    logs: etLogs.slice(-200)
  };
}

/* ---------------------- 已连接节点（easytier-cli） ---------------------- */

const ET_CLI_BIN = process.env.ET_CLI_BIN || 'easytier-cli';

function etCli(args, timeout) {
  const r = spawnSync(ET_CLI_BIN, ['-p', etRpcPortal].concat(args), { encoding: 'utf8', timeout: timeout || 5000 });
  if (r && r.error) return { ok: false, error: String(r.error.message || r.error) };
  const out = String(r.stdout || '').trim();
  const errText = String(r.stderr || '').trim();
  if (!out) return { ok: false, error: errText || 'easytier-cli 无输出' };
  return { ok: true, raw: out };
}

function etPeers() {
  if (!etProc) return { available: true, peers: [], self: null, message: '节点未运行' };

  const cli = etCli(['-o', 'json', 'peer'], 5000);
  if (!cli.ok) {
    return {
      available: false,
      peers: [],
      self: null,
      message: '读取失败：' + cli.error + '（需要镜像/安装包里带 easytier-cli，且 rpc-portal 为 ' + etRpcPortal + '）'
    };
  }

  let rows = [];
  try {
    rows = JSON.parse(cli.raw);
    if (!Array.isArray(rows)) rows = [];
  } catch (e) {
    return { available: false, peers: [], self: null, message: 'easytier-cli 输出解析失败' };
  }

  const mapped = rows.map(function (r) {
    const self = String(r.cost || '').toLowerCase() === 'local';
    return {
      id: String(r.id || ''),
      hostname: String(r.hostname || '(未命名)'),
      ipv4: String(r.ipv4 || ''),
      cidr: String(r.cidr || ''),
      cost: String(r.cost || ''),
      // cost: Local / p2p / relay，统一成中文标识
      kind: self ? '本机' : (/^p2p/i.test(r.cost || '') ? 'P2P' : (/relay/i.test(r.cost || '') ? '中继' : (r.cost || '未知'))),
      self: self,
      latency: String(r.lat_ms == null ? '' : r.lat_ms),
      loss: String(r.loss_rate == null ? '' : r.loss_rate),
      rx: String(r.rx_bytes == null ? '' : r.rx_bytes),
      tx: String(r.tx_bytes == null ? '' : r.tx_bytes),
      tunnel: String(r.tunnel_proto == null ? '' : r.tunnel_proto),
      natType: String(r.nat_type || ''),
      version: String(r.version || '')
    };
  });

  const selfRow = mapped.filter(function (p) { return p.self; })[0] || null;

  // DHCP 模式下自机拿到的虚拟 IP 在 node 信息里
  let nodeInfo = null;
  const node = etCli(['-o', 'json', 'node'], 5000);
  if (node.ok) {
    try {
      const n = JSON.parse(node.raw);
      nodeInfo = {
        hostname: String(n.hostname || ''),
        ipv4: String(n.ipv4_addr || ''),
        version: String(n.version || ''),
        listeners: Array.isArray(n.listeners) ? n.listeners : []
      };
    } catch (e) { nodeInfo = null; }
  }

  const others = mapped.filter(function (p) { return !p.self; });

  return {
    available: true,
    peers: others,
    self: selfRow,
    node: nodeInfo,
    total: others.length,
    message: ''
  };
}

/* ---------------------- easytier-core 进程生命周期 ---------------------- */

function etReadPidFile() {
  try {
    const pid = Number(String(fs.readFileSync(ET_PID_FILE, 'utf8')).trim());
    return pid > 0 ? pid : 0;
  } catch (e) { return 0; }
}

function etPidAlive(pid) {
  if (!pid) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (e) {
    // EPERM 说明进程存在但没权限，仍算活着
    return e && e.code === 'EPERM';
  }
}

function etDropPidFile() {
  etPidFilePid = 0;
  try { fs.unlinkSync(ET_PID_FILE); } catch (e) {}
}

function etProcCmd(pid) {
  try {
    return fs.readFileSync('/proc/' + String(pid) + '/cmdline', 'utf8').replace(/\0/g, ' ').trim();
  } catch (e) { return ''; }
}

// 判断这条命令行是不是「我们这套面板拉起来的」easytier：
// 没写 --rpc-portal（老版本/手工起的）或者写的正好是 15888-15895，都算我们的；
// 明确指定了别的 rpc 门户的，视为另一个独立实例，不动它。
function etIsOurCore(cmd) {
  if (!/easytier-core/.test(cmd)) return false;
  const m = cmd.match(/--rpc-portal[=\s]+([^\s]+)/);
  if (!m) return true;
  return /:1588[0-9]/.test(m[1]);
}

// 扫 /proc 找出「我们自己的」残留 easytier-core（老版本没有 pid 文件时只能靠这个）
function etScanStrayPids() {
  if (process.platform !== 'linux') return [];
  const found = [];
  let dirs = [];
  try { dirs = fs.readdirSync('/proc'); } catch (e) { return found; }
  dirs.forEach(function (d) {
    if (!/^\d+$/.test(d)) return;
    const pid = Number(d);
    if (pid === process.pid) return;
    if (etIsOurCore(etProcCmd(pid))) found.push(pid);
  });
  return found;
}

// 从监听配置里取出要占用的端口号（11010 / tcp://0.0.0.0:11010 / udp://:11010/11223 都认）
function etListenPorts(cfg) {
  if (cfg && cfg.noListener) return [];
  const raw = String((cfg && cfg.listeners) || '11010');
  const ports = [];
  raw.split(/[,\s]+/).filter(Boolean).forEach(function (item) {
    const re = /:(\d{2,5})/g;
    let m;
    while ((m = re.exec(item)) !== null) {
      const p = Number(m[1]);
      if (p > 0 && ports.indexOf(p) < 0) ports.push(p);
    }
  });
  if (!ports.length) ports.push(11010);
  return ports;
}

// 内核拿到 11010 这类端口后会派生 tcp/udp/wg/ws/quic/wss/faketcp 一串相邻端口（实测 11010-11013），
// 冲突检查要连派生端口一起看，否则「11012 被占」照样会 bind 失败
function etLikelyPorts(cfg) {
  const base = etListenPorts(cfg);
  const out = [];
  base.forEach(function (p) {
    for (let i = 0; i <= 3; i++) {
      if (out.indexOf(p + i) < 0) out.push(p + i);
    }
  });
  return out;
}

// 找出正在监听这些端口的进程：读 /proc/net/{tcp,tcp6,udp,udp6} 拿 inode，再到 /proc/*/fd 里对
function etListenOwners(ports) {
  if (process.platform !== 'linux') return [];
  const wanted = ports.map(function (p) { return String(p); });
  const inodes = {};
  ['/proc/net/tcp', '/proc/net/tcp6', '/proc/net/udp', '/proc/net/udp6'].forEach(function (file) {
    let text = '';
    try { text = fs.readFileSync(file, 'utf8'); } catch (e) { return; }
    text.split('\n').slice(1).forEach(function (line) {
      const cols = line.trim().split(/\s+/);
      if (cols.length < 10) return;
      const local = cols[1] || '';
      const seg = local.split(':');
      if (seg.length < 2) return;
      const port = parseInt(seg[1], 16);
      if (!port || wanted.indexOf(String(port)) < 0) return;
      // st 0A = LISTEN（tcp），udp 只认已经绑上的（07/0A）
      const inode = cols[9];
      if (inode && inode !== '0') inodes[inode] = true;
    });
  });
  const keys = Object.keys(inodes);
  if (!keys.length) return [];

  const owners = [];
  let dirs = [];
  try { dirs = fs.readdirSync('/proc'); } catch (e) { return owners; }
  dirs.forEach(function (d) {
    if (!/^\d+$/.test(d)) return;
    let fds = [];
    try { fds = fs.readdirSync('/proc/' + d + '/fd'); } catch (e) { return; }
    for (let i = 0; i < fds.length; i++) {
      let link = '';
      try { link = fs.readlinkSync('/proc/' + d + '/fd/' + fds[i]); } catch (e) { continue; }
      const m = link.match(/^socket:\[(\d+)\]$/);
      if (m && inodes[m[1]]) {
        owners.push({ pid: Number(d), cmd: etProcCmd(d) });
        return;
      }
    }
  });
  return owners;
}

// 端口被我们自己残留的内核占着就清掉；被别的程序占着（比如旧 Docker 版的 docker-proxy）就报出来，
// 不再无脑重启——否则只会一直 bind 失败、日志刷「第 N 次重启」
async function etFreeListenPorts(ports) {
  const owners = etListenOwners(ports);
  if (!owners.length) return [];
  const ours = owners.filter(function (o) { return o.pid !== process.pid && etIsOurCore(o.cmd); });
  const others = owners.filter(function (o) { return o.pid !== process.pid && !etIsOurCore(o.cmd); });

  if (ours.length) {
    etLog('[console] 监听端口被残留的 easytier-core 占用（pid '
      + ours.map(function (o) { return o.pid; }).join(',') + '），先结束它');
    etSignalPids(ours.map(function (o) { return o.pid; }), 'SIGTERM');
    for (let i = 0; i < 30; i++) {
      if (!ours.some(function (o) { return etPidAlive(o.pid); })) break;
      await new Promise(function (r) { setTimeout(r, 100); });
    }
    const still = ours.filter(function (o) { return etPidAlive(o.pid); });
    if (still.length) etSignalPids(still.map(function (o) { return o.pid; }), 'SIGKILL');
    await new Promise(function (r) { setTimeout(r, 300); });
  }

  return others.map(function (o) {
    const name = (o.cmd.split(' ')[0] || '').split('/').pop() || '未知进程';
    return { pid: o.pid, name: name, cmd: o.cmd.slice(0, 200) };
  });
}

function etBlockerText(blockers, ports) {
  if (!blockers.length) return '';
  const first = blockers[0];
  let hint = '请先结束占用进程，或在「进阶参数」里把监听端口改掉';
  if (/docker|containerd|podman/.test(first.cmd)) {
    hint = '这是旧 Docker 版留下的端口转发进程，先执行 docker rm -f 旧容器（或 docker ps 找到 11010 的容器）再启动';
  } else if (/nps|frp|nginx|caddy|haproxy/.test(first.cmd)) {
    hint = '这条端口被别的服务占用，换个监听端口即可';
  }
  return '监听端口 ' + ports.join('/') + ' 已被 pid ' + first.pid + '（' + first.name + '）占用：' + hint;
}

function etSignalPids(pids, sig) {
  pids.forEach(function (pid) {
    try { process.kill(pid, sig); } catch (e) {}
  });
}

// 结束上一次残留的 easytier-core（面板重启/升级后很常见）：
// 不清理的话它会一直占着监听端口和 rpc 门户，新进程起来立刻 bind 失败退出，
// 表现就是「EasyTier 一直自己停止」。
async function etKillStale() {
  let pid = etPidFilePid || etReadPidFile();
  const strays = etScanStrayPids().filter(function (p) { return p !== pid; });
  if (!etPidAlive(pid)) pid = 0;
  if (!pid && !strays.length) { etDropPidFile(); return false; }

  if (pid) etLog('[console] 发现残留的 easytier-core (pid ' + pid + ')，先结束它再启动新进程');
  if (strays.length) etLog('[console] 发现残留的 easytier-core 进程：' + strays.join(',') + '，一并结束');

  const all = (pid ? [pid] : []).concat(strays);
  etSignalPids(all, 'SIGTERM');
  for (let i = 0; i < 30; i++) {
    if (!all.some(etPidAlive)) break;
    await new Promise(function (r) { setTimeout(r, 100); });
  }
  const still = all.filter(etPidAlive);
  if (still.length) {
    etSignalPids(still, 'SIGKILL');
    for (let i = 0; i < 20; i++) {
      if (!still.some(etPidAlive)) break;
      await new Promise(function (r) { setTimeout(r, 100); });
    }
  }
  etDropPidFile();
  return true;
}

function etPortFree(portal) {
  return new Promise(function (resolve) {
    const hp = String(portal).split(':');
    const srv = net.createServer();
    srv.once('error', function () { resolve(false); });
    srv.once('listening', function () { srv.close(function () { resolve(true); }); });
    srv.listen(Number(hp[1]), hp[0] || '127.0.0.1');
  });
}

// rpc 门户被别的进程占着时，从 15888 往后再挑一个能绑的端口，保证内核仍能起来
async function etEnsureRpcPortal() {
  const hp = String(etRpcPortal).split(':');
  const base = Number(hp[1]) || 15888;
  for (let i = 0; i < 8; i++) {
    const cand = (hp[0] || '127.0.0.1') + ':' + (base + i);
    if (await etPortFree(cand)) {
      if (cand !== etRpcPortal) etLog('[console] rpc 门户 ' + etRpcPortal + ' 被占用，改用 ' + cand);
      etRpcPortal = cand;
      return cand;
    }
  }
  return etRpcPortal;
}

function spawnEt(cfg) {
  return new Promise(function (resolve, reject) {
    const proc = spawn(ET_BIN, etArgs(cfg), { stdio: ['ignore', 'pipe', 'pipe'] });
    etProc = proc;

    ['stdout', 'stderr'].forEach(function (name) {
      proc[name].on('data', function (chunk) {
        etPartial[name] += chunk.toString('utf8');
        const lines = etPartial[name].split(/\r?\n/);
        etPartial[name] = lines.pop();
        lines.forEach(etLog);
      });
    });

    proc.once('spawn', function () {
      etStartedAt = Date.now();
      etLastExit = '';
      etPidFilePid = proc.pid;
      try {
        fs.mkdirSync(ET_DIR, { recursive: true });
        fs.writeFileSync(ET_PID_FILE, String(proc.pid));
      } catch (e) {}
      etLog('[console] 已启动 easytier-core (pid ' + proc.pid + ')');
      resolve();
    });

    proc.once('error', function (e) {
      etLog('[console] 无法启动 easytier-core: ' + e.message);
      if (etProc === proc) {
        etProc = null;
        etStartedAt = 0;
      }
      reject(new Error('无法启动 easytier-core: ' + e.message));
    });

    proc.on('exit', function (code, signal) {
      if (etProc === proc) {
        etProc = null;
        etStartedAt = 0;
      }
      if (etPidFilePid === proc.pid) etDropPidFile();
      const alive = etStartedAt ? Math.floor((Date.now() - etStartedAt) / 1000) : 0;
      etLog('[console] easytier-core 退出 code=' + code + ' signal=' + (signal || '') + '，运行 ' + alive + ' 秒');
      etLastExit = '退出 code=' + code + (signal ? ' signal=' + signal : '')
        + (alive ? '（运行 ' + alive + ' 秒）' : '（启动即退出）');

      // 跑满 60 秒算稳定，重新计数退避
      if (alive >= 60) {
        etRestartCount = 0;
        etBlockReason = '';
      }

      // 启动即退出时顺手查一次端口归属，是外部程序占着就把原因写进面板（不打日志刷屏）
      if (alive <= 2 && code !== 0) {
        const ports = etLikelyPorts(readEtConfig());
        etFreeListenPorts(ports).then(function (b) {
          if (b.length) {
            etBlockReason = etBlockerText(b, ports);
            etLog('[console] ' + etBlockReason);
          }
        }).catch(function () {});
      }

      if (!etManualStop && readEtConfig().enabled) {
        // 连续启动即失败到上限就不再空转，把原因留在面板上等人工处理
        if (alive <= 1 && etRestartCount >= ET_RESTART_MAX) {
          etBlockReason = (etBlockReason ? etBlockReason + '；' : '')
            + '连续 ' + etRestartCount + ' 次启动即退出，已暂停自动重启，请查看日志后点「启动」重试';
          etLog('[console] 已暂停自动重启：' + etBlockReason);
          return;
        }
        const delays = [3, 5, 10, 20, 30];
        const wait = (delays[Math.min(etRestartCount, delays.length - 1)]) * 1000;
        etRestartCount += 1;
        etLog('[console] ' + (wait / 1000) + ' 秒后自动重启（第 ' + etRestartCount + ' 次）');
        clearTimeout(etRestartTimer);
        etRestartTimer = setTimeout(function () {
          startEt(readEtConfig()).catch(function (e) {
            etLog('[console] 重启失败: ' + e.message);
            etBlockReason = e.message;
          });
        }, wait);
      }
    });
  });
}

async function stopEt() {
  clearTimeout(etRestartTimer);
  etManualStop = true;
  const proc = etProc;
  try {
    if (proc) {
      await new Promise(function (resolve) {
        const done = function () { resolve(); };
        proc.once('exit', done);
        proc.kill('SIGTERM');
        setTimeout(function () {
          if (etProc === proc) proc.kill('SIGKILL');
          resolve();
        }, 4000);
      });
    }
    // 无论有没有句柄，都把 pid 文件里的残留进程清掉
    await etKillStale();
  } finally {
    etManualStop = false;
  }
  etRestartCount = 0;
  etLog('[console] easytier-core 已停止');
}

async function startEt(cfg) {
  clearTimeout(etRestartTimer);
  if (etProc) await stopEt();
  if (!cfg.networkName || !cfg.networkSecret) throw new Error('请填写网络名称和网络密码');
  // 先清残留，否则端口/rpc 被占着，新进程会「启动即退出」
  await etKillStale();
  await etEnsureRpcPortal();

  // 监听端口如果被别的进程（典型是旧 Docker 版的 docker-proxy）占着，
  // 直接报清楚原因，不要 spawn 出去让它 bind 失败再无限重启
  const listenPorts = etLikelyPorts(cfg);
  const blockers = await etFreeListenPorts(listenPorts);
  if (blockers.length) {
    etBlockReason = etBlockerText(blockers, listenPorts);
    etLog('[console] ' + etBlockReason);
    throw new Error(etBlockReason);
  }
  etBlockReason = '';

  etLogs = [];
  etPartial.stdout = '';
  etPartial.stderr = '';
  await spawnEt(cfg);
}

const server = http.createServer(function (req, res) {
  const url = new URL(req.url, 'http://127.0.0.1');

  let route = url.pathname;
  if (route.indexOf(API_PREFIX) === 0) {
    route = route.slice(API_PREFIX.length) || '/';
    return handle(req, res, route, url).catch(function (e) {
      send(res, 500, { message: e.message || '服务器内部错误' });
    });
  }

  if (req.method === 'GET' || req.method === 'HEAD') {
    return serveStatic(req, res, url);
  }
  return send(res, 404, { message: '接口不存在' });
});

// 启动时按已保存的域名重建一次 Caddy 片段，保证文件存在且内容一致
try {
  writeSnippet(readDomains());
} catch (e) {
  console.error('[console] 写入 Caddy 配置片段失败:', e.message);
}

readAccount();

// 日志保留 3 天：启动即清一次，之后每 6 小时检查
logs.schedule();

const etBoot = readEtConfig();
if (etBoot.enabled) {
  setTimeout(function () {
    startEt(etBoot).catch(function (e) { etLog('[console] EasyTier 启动失败: ' + e.message); });
  }, 1200);
} else {
  // 没开自动启动时，顺手清掉上次残留的内核，免得它占着端口
  setTimeout(function () { etKillStale().catch(function () {}); }, 800);
}

// 容器启动后开始 DDNS 定时检查
ddns.start();

// 动态端口代理按上次的开关状态自动恢复
setTimeout(function () {
  proxy.bootStart().catch(function (e) { console.log('[proxy] 启动失败: ' + e.message); });
}, 1500);

// 服务端版：内置 NPS 服务端并自动拉起；客户端版：改为连接远端 NPS 的 npc
if (EDITION === 'client') {
  setTimeout(function () {
    npc.bootStart().catch(function (e) {
      console.error('[console] NPC 启动失败:', e.message);
    });
  }, 800);
} else {
  nps.ensureConf();
  setTimeout(function () {
    nps.bootStart().catch(function (e) {
      console.error('[console] NPS 启动失败:', e.message);
    });
  }, 800);
}

server.listen(PORT, HOST, function () {
  console.log('[console] Meeko 面板服务已启动（' + EDITION + ' 版），监听 ' + HOST + ':' + PORT);
});
