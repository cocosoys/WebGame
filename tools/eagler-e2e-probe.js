// Eagler 端到端探针：真浏览器 + 干净 profile，逐 5 秒采样遮罩文字，抓 WS/控制台事件。
// 目标：验证「阶段化遮罩 + WS 是否真的建立 + 服务端是否收到 EaglerX CLIENT_VERSION」。
// 用法：node tools/eagler-e2e-probe.js [url]
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { spawn } = require('child_process');
const WebSocket = require('ws');

const targetUrl = process.argv[2]
  || 'https://192.168.59.129:25574/web/plugins/WebGame/eagler/1/?user=CertTest';
const profileB64 = 'H4sIAAAAAAAAClXMUQqAIBCE4YEQ1Gt5hLqAyD6IZOKu599YiqB5/Bj+CAS4kgcxbBvimMQkKQ96oSyW6zRQVQ1w3Gp/7h5+Mc2eT4JPNOUglq+xt9p/DQNr4AZtEt7+dwAAAA==';
const port = 9447;
const browser = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const TOTAL_MS = Number(process.env.WG_TOTAL_MS || 90000);
const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'eagler-e2e-'));
const proc = spawn(browser, [
  `--remote-debugging-port=${port}`,
  `--user-data-dir=${profileDir}`,
  '--no-first-run',
  '--no-default-browser-check',
  '--ignore-certificate-errors',
  '--autoplay-policy=no-user-gesture-required',
  // 远程桌面锁屏/窗口被遮挡时，Chrome 会把后台定时器降频到 ~1 次/分钟，
  // 客户端自己的 "Game will launch in N..." 就会被冻在倒计时上（假故障）。
  '--disable-background-timer-throttling',
  '--disable-backgrounding-occluded-windows',
  '--disable-renderer-backgrounding',
  '--disable-features=CalculateNativeWinOcclusion',
  'about:blank'
], { stdio: 'ignore', windowsHide: true });

function getJson(url) {
  return new Promise((resolve, reject) => {
    http.get(url, res => {
      let body = '';
      res.on('data', d => { body += d; });
      res.on('end', () => { try { resolve(JSON.parse(body)); } catch (e) { reject(e); } });
    }).on('error', reject);
  });
}
const sleep = ms => new Promise(r => setTimeout(r, ms));

(async () => {
  let page;
  for (let i = 0; i < 80; i++) {
    try {
      const list = await getJson(`http://127.0.0.1:${port}/json/list`);
      page = list.find(t => t.type === 'page');
      if (page) break;
    } catch (_) {}
    await sleep(250);
  }
  if (!page) throw new Error('no page');

  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.once('open', res); ws.once('error', rej); });
  let nextId = 0;
  const pending = new Map();
  const events = [];
  ws.on('message', raw => {
    let m; try { m = JSON.parse(String(raw)); } catch (_) { return; }
    if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); return; }
    if (!m.method) return;
    const p = m.params || {};
    if (m.method === 'Runtime.consoleAPICalled') {
      const text = (p.args || []).map(a => a.value ?? a.description ?? '').join(' ');
      events.push(['console', p.type, text]);
    } else if (m.method === 'Runtime.exceptionThrown') {
      events.push(['exception', p.exceptionDetails?.text || '', p.exceptionDetails?.exception?.description || '']);
    } else if (m.method === 'Log.entryAdded') {
      events.push(['log', p.entry?.level || '', p.entry?.text || '']);
    } else if (m.method === 'Network.webSocketCreated') {
      events.push(['ws-created', Date.now(), p.url || '']);
    } else if (m.method === 'Network.webSocketHandshakeResponseReceived') {
      events.push(['ws-handshake-response', Date.now(), p.response?.status || '']);
    } else if (m.method === 'Network.webSocketFrameError') {
      events.push(['ws-frame-error', Date.now(), p.errorMessage || '']);
    } else if (m.method === 'Network.webSocketClosed') {
      events.push(['ws-closed', Date.now(), p.code || '', p.reason || '']);
    } else if (m.method === 'Network.loadingFailed') {
      events.push(['loadingFailed', Date.now(), p.errorText || '', p.blockedReason || '']);
    }
  });
  function cmd(method, params) {
    return new Promise(resolve => {
      const id = ++nextId;
      pending.set(id, resolve);
      ws.send(JSON.stringify({ id, method, params: params || {} }));
    });
  }
  await cmd('Page.enable');
  await cmd('Runtime.enable');
  await cmd('Network.enable');
  await cmd('Log.enable');
  const inject = `try{localStorage.setItem('wg_auto_pending','CertTest');localStorage.setItem('_eaglercraft_1.12.p','${profileB64}');}catch(e){}`;
  await cmd('Page.addScriptToEvaluateOnNewDocument', { source: inject });
  // WG_BLOCK=1：拦掉所有 eagler 的 WebSocket，验证"失败遮罩"是否给出真实原因
  if (process.env.WG_BLOCK) {
    await cmd('Network.setBlockedURLs', { urls: ['wss://*/*', 'ws://*/*'] });
    console.log('BLOCKING eagler websockets');
  }
  const t0 = Date.now();
  await cmd('Page.navigate', { url: targetUrl });

  // 逐 5 秒采样页面状态：遮罩标题/详情/已用时间 + canvas 是否出现 + 是否有 WS
  for (let t = 5000; t <= TOTAL_MS; t += 5000) {
    await sleep(5000);
    const r = await cmd('Runtime.evaluate', {
      expression: `JSON.stringify({
        href: location.href,
        overlay: (function(){var o=document.getElementById('wg_overlay');return o?{
          title:(document.getElementById('wg_title')||{}).textContent,
          detail:(document.getElementById('wg_detail')||{}).textContent,
          elapsed:(document.getElementById('wg_elapsed')||{}).textContent,
          extra:(document.getElementById('wg_extra')||{}).textContent,
          retry: !!document.getElementById('wg_retry')}:null})(),
        end: (function(){var o=document.getElementById('wg_end_overlay');return o?o.innerText.slice(0,300):null})(),
        canvas: !!document.querySelector('#game_frame canvas') || !!document.querySelector('canvas'),
        bodyText: document.body ? document.body.innerText.slice(0,200) : null
      })`, returnByValue: true
    });
    console.log('T+' + ((Date.now() - t0) / 1000).toFixed(0) + 's', r.result?.result?.value);
  }

  const interesting = events.filter(e => {
    if (['ws-created', 'ws-handshake-response', 'ws-frame-error', 'ws-closed', 'exception', 'loadingFailed'].includes(e[0])) return true;
    const txt = String(e.slice(1).join(' '));
    return /WebGame|WebSocket|Handshake|Connecting|SSL|cert|Failed/.test(txt);
  });
  console.log('EVENTS', JSON.stringify(interesting.slice(-60), null, 2));
  // 截图留证（默认写到 tools/shots/eagler-ingame.png，可用 WG_SHOT 覆盖路径）
  if (process.env.WG_SHOT !== '0') {
    try {
      const shot = await cmd('Page.captureScreenshot', { format: 'png' });
      const out = process.env.WG_SHOT || path.join(__dirname, 'shots', 'eagler-ingame.png');
      fs.mkdirSync(path.dirname(out), { recursive: true });
      fs.writeFileSync(out, Buffer.from(shot.result.data, 'base64'));
      console.log('SHOT', out);
    } catch (e) { console.log('shot failed', e.message); }
  }
  ws.close();
  proc.kill();
  setTimeout(() => { try { fs.rmSync(profileDir, { recursive: true, force: true }); } catch (_) {} }, 1000);
})().catch(e => { console.error(e); proc.kill(); process.exitCode = 2; });

