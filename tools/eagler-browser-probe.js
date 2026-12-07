const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { spawn } = require('child_process');
const WebSocket = require('ws');

const targetUrl = 'https://192.168.59.129:25574/web/plugins/WebGame/eagler/1/index.html';
const profileB64 = 'H4sIAAAAAAAAClXMUQqAIBCE4YEQ1Gt5hLqAyD6IZOKu599YiqB5/Bj+CAS4kgcxbBvimMQkKQ96oSyW6zRQVQ1w3Gp/7h5+Mc2eT4JPNOUglq+xt9p/DQNr4AZtEt7+dwAAAA==';
const port = 9446;
const browser = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'eagler-probe-'));
const proc = spawn(browser, [
  `--remote-debugging-port=${port}`,
  `--user-data-dir=${profileDir}`,
  '--no-first-run',
  '--no-default-browser-check',
  '--autoplay-policy=no-user-gesture-required',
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
      events.push(['ws-created', p.url || '']);
    } else if (m.method === 'Network.webSocketWillSendHandshakeRequest') {
      events.push(['ws-handshake-request', p.requestId || '']);
    } else if (m.method === 'Network.webSocketHandshakeResponseReceived') {
      events.push(['ws-handshake-response', p.response?.status || '', p.response?.headersText || '']);
    } else if (m.method === 'Network.webSocketFrameError') {
      events.push(['ws-frame-error', p.errorMessage || '']);
    } else if (m.method === 'Network.webSocketClosed') {
      events.push(['ws-closed', p.code || '', p.reason || '']);
    } else if (m.method === 'Network.loadingFailed') {
      events.push(['loadingFailed', p.errorText || '', p.blockedReason || '']);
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
  await cmd('Page.navigate', { url: targetUrl });
  await sleep(30000);
  let r = await cmd('Runtime.evaluate', { expression: "JSON.stringify({href:location.href,body:document.body?document.body.innerText.slice(0,400):null,pending:localStorage.getItem('wg_auto_pending'),p:localStorage.getItem('_eaglercraft_1.12.p')?localStorage.getItem('_eaglercraft_1.12.p').length:0})", returnByValue: true });
  console.log('STATE', JSON.stringify(r.result?.result?.value || r.result));
  const compact = events.filter(e => {
    if (['ws-created','ws-handshake-request','ws-handshake-response','ws-frame-error','ws-closed','exception','loadingFailed'].includes(e[0])) return true;
    const t = String(e.slice(1).join(' '));
    return /Connecting|Handshake|WebSocket|SSL|cert|Failed|error|Error/.test(t);
  });
  console.log('EVENTS', JSON.stringify(compact.slice(-40), null, 2));
  ws.close();
  proc.kill();
  setTimeout(() => { try { fs.rmSync(profileDir, { recursive: true, force: true }); } catch (_) {} }, 1000);
})().catch(e => { console.error(e); proc.kill(); process.exitCode = 2; });
