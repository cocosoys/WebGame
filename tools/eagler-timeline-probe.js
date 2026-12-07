// 时间线探针：从页面加载开始，逐秒记录"客户端到底走到哪一步"，直到进服或超时。
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { spawn } = require('child_process');
const WebSocket = require('ws');

const targetUrl = process.argv[2] || 'https://192.168.59.129:25574/web/plugins/WebGame/eagler/1/index.html';
const profileB64 = 'H4sIAAAAAAAAClXMUQqAIBCE4YEQ1Gt5hLqAyD6IZOKu599YiqB5/Bj+CAS4kgcxbBvimMQkKQ96oSyW6zRQVQ1w3Gp/7h5+Mc2eT4JPNOUglq+xt9p/DQNr4AZtEt7+dwAAAA==';
const port = 9457;
const browser = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'eagler-timeline-'));
const maxMs = Number(process.env.MAX_MS || 120000);

const proc = spawn(browser, [
  `--remote-debugging-port=${port}`, `--user-data-dir=${profileDir}`,
  '--no-first-run', '--no-default-browser-check', '--ignore-certificate-errors',
  '--autoplay-policy=no-user-gesture-required', 'about:blank',
], { stdio: 'ignore', windowsHide: true });

const getJson = u => new Promise((res, rej) => http.get(u, r => { let b = ''; r.on('data', d => b += d); r.on('end', () => { try { res(JSON.parse(b)); } catch (e) { rej(e); } }); }).on('error', rej));
const sleep = ms => new Promise(r => setTimeout(r, ms));

(async () => {
  let page;
  for (let i = 0; i < 100; i++) {
    try { page = (await getJson(`http://127.0.0.1:${port}/json/list`)).find(t => t.type === 'page'); if (page) break; } catch (_) {}
    await sleep(250);
  }
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.once('open', res); ws.once('error', rej); });
  let id = 0; const pend = new Map();
  const t0 = Date.now();
  const ev = [];
  ws.on('message', raw => {
    let m; try { m = JSON.parse(String(raw)); } catch (_) { return; }
    if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); return; }
    const p = m.params || {};
    const at = ((Date.now() - t0) / 1000).toFixed(1);
    if (m.method === 'Network.webSocketCreated') ev.push(`${at}s ws-created ${p.url}`);
    else if (m.method === 'Network.webSocketHandshakeResponseReceived') ev.push(`${at}s ws-101 ${p.response && p.response.status}`);
    else if (m.method === 'Network.webSocketFrameError') ev.push(`${at}s ws-frame-error ${p.errorMessage}`);
    else if (m.method === 'Network.webSocketClosed') ev.push(`${at}s ws-closed code=${p.code} reason=${p.reason}`);
    else if (m.method === 'Network.loadingFailed') ev.push(`${at}s loadingFailed ${p.errorText}`);
    else if (m.method === 'Runtime.exceptionThrown') ev.push(`${at}s EXC ${p.exceptionDetails && p.exceptionDetails.text}`);
    else if (m.method === 'Runtime.consoleAPICalled') {
      const t = (p.args || []).map(a => a.value ?? a.description ?? '').join(' ');
      if (/Connecting|Handshake|WebSocket|timed out|Timed out|error|Error|server/i.test(t)) ev.push(`${at}s console ${t.slice(0, 180)}`);
    }
  });
  const cmd = (method, params) => new Promise(res => { const i = ++id; pend.set(i, res); ws.send(JSON.stringify({ id: i, method, params: params || {} })); });

  await cmd('Page.enable'); await cmd('Runtime.enable'); await cmd('Network.enable'); await cmd('Log.enable');
  await cmd('Page.addScriptToEvaluateOnNewDocument', { source:
    `try{localStorage.setItem('wg_auto_pending','TLProbe');localStorage.setItem('_eaglercraft_1.12.p','${profileB64}');}catch(e){}` });
  await cmd('Page.navigate', { url: targetUrl });

  let last = '';
  while (Date.now() - t0 < maxMs) {
    await sleep(4000);
    const r = await cmd('Runtime.evaluate', { expression:
      `(function(){var b=document.body?document.body.innerText.replace(/\\s+/g,' ').slice(0,140):'';return b;})()`, returnByValue: true });
    const body = (r.result && r.result.result && r.result.result.value) || '';
    const at = ((Date.now() - t0) / 1000).toFixed(1);
    if (body !== last) { console.log(`[${at}s] ${body}`); last = body; }
    if (/进入服务器|Handshake Success|Select Server|单人游戏|多人游戏/.test(body)) { console.log(`[${at}s] 已到目标界面`); break; }
  }
  console.log('--- 关键事件 ---');
  ev.slice(-40).forEach(x => console.log(x));
  ws.close(); proc.kill();
  setTimeout(() => { try { fs.rmSync(profileDir, { recursive: true, force: true }); } catch (_) {} }, 800);
})().catch(e => { console.error('ERR', e); proc.kill(); process.exit(1); });
