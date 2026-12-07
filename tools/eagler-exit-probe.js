// Eagler 自动回选择界面验证：
// 1) 无头 Edge 登录 Eagler（预置 pending 名字，跳过名称页）
// 2) 等到控制台出现 "<名字> joined the game"
// 3) 用 RCON 把该玩家踢出（模拟“游戏结束”）
// 4) 观察 WS close 的 code/reason 与页面最终 URL（期望 code=1000、reason 以 WG_END 开头、URL 变成 /play/）
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const net = require('net');
const { spawn } = require('child_process');
const WebSocket = require('ws');

const TEST_USER = process.argv[2] || 'ExitTest';
const targetUrl = 'https://192.168.59.129:25574/web/plugins/WebGame/eagler/1/index.html';
const profileB64 = 'H4sIAAAAAAAAClXMUQqAIBCE4YEQ1Gt5hLqAyD6IZOKu599YiqB5/Bj+CAS4kgcxbBvimMQkKQ96oSyW6zRQVQ1w3Gp/7h5+Mc2eT4JPNOUglq+xt9p/DQNr4AZtEt7+dwAAAA==';
const port = 9451;
const browser = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'eagler-exit-'));
const proc = spawn(browser, [
  `--remote-debugging-port=${port}`,
  `--user-data-dir=${profileDir}`,
  '--no-first-run',
  '--no-default-browser-check',
  '--autoplay-policy=no-user-gesture-required',
  'about:blank'
], { stdio: 'ignore', windowsHide: true });

const sleep = ms => new Promise(r => setTimeout(r, ms));

function getJson(url) {
  return new Promise((resolve, reject) => {
    http.get(url, res => {
      let body = '';
      res.on('data', d => { body += d; });
      res.on('end', () => { try { resolve(JSON.parse(body)); } catch (e) { reject(e); } });
    }).on('error', reject);
  });
}

function rcon(cmd) {
  return new Promise((resolve) => {
    const sock = net.createConnection({ host: '127.0.0.1', port: 25584 });
    let buf = Buffer.alloc(0);
    let authed = false;
    const out = [];
    sock.setTimeout(8000);
    const pkt = (id, type, body) => {
      const payload = Buffer.from(body, 'utf8');
      const p = Buffer.alloc(14 + payload.length);
      p.writeInt32LE(p.length - 4, 0);
      p.writeInt32LE(id, 4);
      p.writeInt32LE(type, 8);
      payload.copy(p, 12);
      return p;
    };
    sock.on('connect', () => sock.write(pkt(1, 3, 'webgame123')));
    sock.on('data', chunk => {
      buf = Buffer.concat([buf, chunk]);
      while (buf.length >= 4) {
        const len = buf.readInt32LE(0);
        if (len < 10 || buf.length < len + 4) break;
        const id = buf.readInt32LE(4);
        const body = buf.subarray(12, 4 + len - 2).toString('utf8');
        buf = buf.subarray(4 + len);
        if (!authed) { authed = true; sock.write(pkt(2, 2, cmd)); continue; }
        out.push(body);
        sock.end();
        resolve(out.join(' | '));
      }
    });
    sock.on('timeout', () => { sock.destroy(); resolve('timeout'); });
    sock.on('error', e => resolve('error ' + e.message));
  });
}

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
      events.push(['console', p.type, (p.args || []).map(a => a.value ?? a.description ?? '').join(' ')]);
    } else if (m.method === 'Runtime.exceptionThrown') {
      events.push(['exception', p.exceptionDetails?.text || '', p.exceptionDetails?.exception?.description || '']);
    } else if (m.method === 'Log.entryAdded') {
      events.push(['log', p.entry?.level || '', p.entry?.text || '']);
    } else if (m.method === 'Network.webSocketCreated') {
      events.push(['ws-created', p.url || '']);
    } else if (m.method === 'Network.webSocketClosed') {
      events.push(['ws-closed', p.code || '', p.reason || '']);
    } else if (m.method === 'Network.loadingFailed') {
      events.push(['loadingFailed', p.errorText || '', p.blockedReason || '']);
    } else if (m.method === 'Page.frameNavigated') {
      if (p.frame && !p.frame.parentId) events.push(['navigated', p.frame.url || '']);
    }
  });
  const cmd = (method, params) => new Promise(resolve => {
    const id = ++nextId;
    pending.set(id, resolve);
    ws.send(JSON.stringify({ id, method, params: params || {} }));
  });

  await cmd('Page.enable');
  await cmd('Runtime.enable');
  await cmd('Network.enable');
  await cmd('Log.enable');
  const inject = `try{localStorage.setItem('wg_auto_pending','${TEST_USER}');`
    + `localStorage.setItem('_eaglercraft_1.12.p','${profileB64}');}catch(e){}`;
  await cmd('Page.addScriptToEvaluateOnNewDocument', { source: inject });
  await cmd('Page.navigate', { url: targetUrl });

  // 等进服
  let joined = false;
  let who = TEST_USER;
  for (let i = 0; i < 90; i++) {
    await sleep(1000);
    const hit = events.find(e => e[0] === 'console' && /joined the game/i.test(String(e[2])));
    if (hit) {
      joined = true;
      const m = String(hit[2]).match(/([A-Za-z0-9_]{3,16})\s+joined the game/);
      if (m) who = m[1];
      break;
    }
  }
  console.log('JOINED=' + joined + ' user=' + who);
  const before = await cmd('Runtime.evaluate', {
    expression: 'JSON.stringify({href:location.href,overlay:!!document.getElementById("wg_end_overlay")})',
    returnByValue: true
  });
  console.log('BEFORE=' + (before.result?.result?.value || ''));

  if (joined) {
    await sleep(2000);
    console.log('KICK=' + await rcon(`kick ${who} 测试：会话结束`));
    await sleep(9000);
  }

  const after = await cmd('Runtime.evaluate', {
    expression: 'JSON.stringify({href:location.href,title:document.title,'
      + 'overlay:document.getElementById("wg_end_overlay")?document.getElementById("wg_end_overlay").innerText:null,'
      + 'body:document.body?document.body.innerText.slice(0,200):null})',
    returnByValue: true
  });
  console.log('AFTER=' + (after.result?.result?.value || ''));
  const compact = events.filter(e => ['ws-created', 'ws-closed', 'exception', 'loadingFailed', 'navigated'].includes(e[0])
    || (e[0] === 'console' && /WebGame|joined|Connection|Handshake|closed/i.test(String(e[2]))));
  console.log('EVENTS=' + JSON.stringify(compact.slice(-25), null, 2));

  ws.close();
  proc.kill();
  setTimeout(() => { try { fs.rmSync(profileDir, { recursive: true, force: true }); } catch (_) {} }, 1000);
  process.exit(0);
})().catch(e => { console.error(e); proc.kill(); process.exitCode = 2; });
