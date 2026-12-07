// 任务栏隐藏 A/B 实测：连上看有没有任务栏 → 断开看恢复 → 再连一次确认能再藏。
// 用法：node taskbar-probe.js
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const https = require('https');
const { spawn } = require('child_process');
const WebSocket = require('ws');

const HOST = '192.168.59.130';
const KEY = 'wHUTup98pWezQyJjAhPZquutLGubdWAu';
const URL_ = `https://${HOST}:8080/#token=${KEY}`;
const PORT = 9461;
const browser = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const shotDir = path.join(__dirname, 'shots');
fs.mkdirSync(shotDir, { recursive: true });
const sleep = ms => new Promise(r => setTimeout(r, ms));

const health = () => new Promise((resolve, reject) => {
  const req = https.get({ host: HOST, port: 8080, path: '/api/v1/health', rejectUnauthorized: false, timeout: 15000,
    headers: { Authorization: `Bearer ${KEY}` } }, res => {
    let b = ''; res.on('data', d => b += d);
    res.on('end', () => { try { resolve(JSON.parse(b)); } catch (e) { reject(e); } });
  });
  req.on('error', reject);
});

const brief = j => JSON.stringify({
  taskbar: j.taskbar, clients: j.clients && j.clients.count,
  stream: j.stream ? [j.stream.width, j.stream.height, j.stream.active] : null,
});

async function launch(tag) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'tb-'));
  const proc = spawn(browser, [
    `--remote-debugging-port=${PORT}`, `--user-data-dir=${dir}`,
    '--no-first-run', '--no-default-browser-check', '--window-size=1600,900',
    '--ignore-certificate-errors', '--allow-insecure-localhost',
    '--autoplay-policy=no-user-gesture-required', 'about:blank',
  ], { stdio: 'ignore', windowsHide: true });

  let page;
  for (let i = 0; i < 100; i++) {
    try {
      const list = await new Promise((res, rej) => http.get(`http://127.0.0.1:${PORT}/json/list`, r => {
        let b = ''; r.on('data', d => b += d); r.on('end', () => res(JSON.parse(b)));
      }).on('error', rej));
      page = list.find(t => t.type === 'page');
      if (page) break;
    } catch (_) {}
    await sleep(250);
  }
  if (!page) throw new Error('no page');

  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.once('open', res); ws.once('error', rej); });
  let id = 0; const pend = new Map();
  ws.on('message', raw => { let m; try { m = JSON.parse(String(raw)); } catch (_) { return; }
    if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); } });
  const send = (method, params) => new Promise(res => { const i = ++id; pend.set(i, res); ws.send(JSON.stringify({ id: i, method, params: params || {} })); });
  const evalJs = async e => { const r = await send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true }); return r.result && r.result.result ? r.result.result.value : undefined; };

  await send('Runtime.enable'); await send('Page.enable');
  await send('Page.navigate', { url: URL_ });
  await sleep(2500);

  // 等视频真的在跑（有帧）
  let frames = 0, video = null;
  for (let i = 0; i < 40; i++) {
    const st = await evalJs(`(function(){var v=document.querySelector('video');if(!v)return null;return {w:v.videoWidth,h:v.videoHeight,t:v.currentTime,rs:v.readyState};})()`);
    if (st && st.w > 0) { video = st; frames = st.t; if (st.t > 1.5) break; }
    await sleep(750);
  }
  console.log(`[${tag}] video =`, JSON.stringify(video));

  const shot = path.join(shotDir, `tb-${tag}.png`);
  const r = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(shot, Buffer.from(r.result.data, 'base64'));
  console.log(`[${tag}] shot = ${shot}`);

  const h = await health();
  console.log(`[${tag}] health =`, brief(h));

  ws.close();
  try { proc.kill(); } catch (_) {}
  await sleep(1200);
  return { shot, health: h };
}

(async () => {
  const a = await launch('connected');
  await sleep(6000);
  const b = await health();
  console.log('[after-close] health =', brief(b));

  const c = await launch('reconnected');
  console.log('DONE');
  process.exit(0);
})().catch(e => { console.error('PROBE ERROR', e); process.exit(1); });
