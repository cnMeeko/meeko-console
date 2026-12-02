'use strict';

// 统一日志落盘：所有功能（面板 / DDNS / NPS / EasyTier / 备份 …）的 console 输出
// 都按天写进 <DATA_DIR>/logs/<feature>-YYYY-MM-DD.log，只保留最近 3 天。

const fs = require('fs');
const path = require('path');

const KEEP_DAYS = Number(process.env.LOG_KEEP_DAYS || 3);
const DIR = path.join(process.env.DATA_DIR || '/data', 'logs');

function dayStamp(d) {
  const t = d || new Date();
  const p = function (n) { return String(n).padStart(2, '0'); };
  return t.getFullYear() + '-' + p(t.getMonth() + 1) + '-' + p(t.getDate());
}

function ensureDir() {
  try { fs.mkdirSync(DIR, { recursive: true }); } catch (e) {}
}

// 从一行日志里认出功能名，用于分文件： [ddns] / [npc] / [easytier] / [backup] / [nps]
function featureOf(line) {
  const m = String(line).match(/^\[([a-zA-Z0-9_-]+)\]/);
  return m ? m[1].toLowerCase() : 'panel';
}

function write(line) {
  const text = String(line == null ? '' : line).replace(/\s+$/, '');
  if (!text) return;
  ensureDir();
  const file = path.join(DIR, featureOf(text) + '-' + dayStamp() + '.log');
  try {
    fs.appendFileSync(file, stamp() + ' ' + text + '\n');
  } catch (e) {}
}

function stamp() {
  const d = new Date();
  const p = function (n) { return String(n).padStart(2, '0'); };
  return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate())
    + ' ' + p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
}

// 删除超过 KEEP_DAYS 天的日志文件：先看文件名里的日期，没有日期的退回 mtime
function prune() {
  ensureDir();
  let files = [];
  try { files = fs.readdirSync(DIR); } catch (e) { return 0; }
  const limit = Date.now() - KEEP_DAYS * 24 * 60 * 60 * 1000;
  let removed = 0;
  files.forEach(function (name) {
    if (!/\.log$/i.test(name)) return;
    const full = path.join(DIR, name);
    let dead = false;
    const m = name.match(/(\d{4})-(\d{2})-(\d{2})/);
    if (m) {
      const t = new Date(m[1] + '-' + m[2] + '-' + m[3] + 'T00:00:00').getTime();
      dead = t < limit;
    } else {
      try { dead = fs.statSync(full).mtimeMs < limit; } catch (e) { return; }
    }
    if (dead) {
      try { fs.unlinkSync(full); removed += 1; } catch (e) {}
    }
  });
  return removed;
}

function dir() { return DIR; }
function keepDays() { return KEEP_DAYS; }

// 启动时立刻清一次，之后每 6 小时一次
function schedule() {
  const n = prune();
  if (n > 0) console.log('[logs] 已清理 ' + n + ' 个超过 ' + KEEP_DAYS + ' 天的日志文件');
  const timer = setInterval(function () { prune(); }, 6 * 60 * 60 * 1000);
  if (timer.unref) timer.unref();
}

module.exports = { write: write, prune: prune, schedule: schedule, dir: dir, keepDays: keepDays };
