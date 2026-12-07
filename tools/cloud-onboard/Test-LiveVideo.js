#!/usr/bin/env node
/*
 * Browser-level acceptance for a WebGame cloud session.
 *
 * It launches Edge/Chrome with a temporary profile, opens the play URL returned by
 * /cloud/session/start, and waits until the proxied live iframe has a real video
 * frame (readyState >= 2 and non-zero videoWidth/videoHeight).
 *
 * Usage:
 *   node Test-LiveVideo.js <play-url> [timeout-seconds]
 *
 * Exit codes: 0 = video frame observed, 2 = timeout/no frame, 3 = bad arguments.
 */
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { spawn } = require('child_process');

let WebSocket;
try {
  WebSocket = require('ws');
} catch (e) {
  console.error('Missing ws module. Run npm install in web/ or set NODE_PATH.');
  process.exit(3);
}

const playUrl = process.argv[2];
const timeoutSec = Number(process.argv[3] || 180);
if (!playUrl || !/^https?:\/\//i.test(playUrl)) {
  console.error('Usage: node Test-LiveVideo.js <http(s)-play-url> [timeout-seconds]');
  process.exit(3);
}

function findBrowser() {
  const candidates = [
    process.env.CLOUD_TEST_BROWSER,
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe'
  ].filter(Boolean);
  for (const p of candidates) {
    try { if (fs.existsSync(p)) return p; } catch (_) {}
  }
  return '';
}

function getJson(url) {
  return new Promise((resolve, reject) => {
    http.get(url, res => {
      let body = '';
      res.on('data', d => { body += d; });
      res.on('end', () => {
        try { resolve(JSON.parse(body)); } catch (e) { reject(e); }
      });
    }).on('error', reject);
  });
}

function sleep(ms) { return new Promise(r => setTimeout(r, ms)); }

async function connectPage(port) {
  // The browser is launched with the target URL, so wait for a page target.
  for (let i = 0; i < 80; i++) {
    try {
      const list = await getJson(`http://127.0.0.1:${port}/json/list`);
      const page = list.find(t => t.type === 'page' && t.webSocketDebuggerUrl);
      if (page) return page;
    } catch (_) {}
    await sleep(250);
  }
  throw new Error('browser page target was not ready');
}

function rpc(ws, id, method, params) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`RPC timeout: ${method}`)), 15000);
    const onMessage = data => {
      let msg;
      try { msg = JSON.parse(String(data)); } catch (_) { return; }
      if (msg.id !== id) return;
      clearTimeout(timer);
      ws.off('message', onMessage);
      if (msg.error) reject(new Error(JSON.stringify(msg.error)));
      else resolve(msg.result || {});
    };
    ws.on('message', onMessage);
    ws.send(JSON.stringify({ id, method, params: params || {} }));
  });
}

(async () => {
  const browser = findBrowser();
  if (!browser) {
    console.error('No Edge/Chrome found. Set CLOUD_TEST_BROWSER to the executable path.');
    process.exit(3);
  }
  const port = 9333;
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'webgame-live-'));
  const args = [
    `--remote-debugging-port=${port}`,
    `--user-data-dir=${profile}`,
    '--no-first-run',
    '--no-default-browser-check',
    '--ignore-certificate-errors',
    '--disable-background-timer-throttling',
    '--disable-renderer-backgrounding',
    '--autoplay-policy=no-user-gesture-required',
    playUrl
  ];
  const proc = spawn(browser, args, { stdio: 'ignore', windowsHide: true });
  let ws;
  try {
    const page = await connectPage(port);
    ws = new WebSocket(page.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      ws.once('open', resolve);
      ws.once('error', reject);
    });
    await rpc(ws, 1, 'Runtime.enable', {});
    const deadline = Date.now() + timeoutSec * 1000;
    let last = null;
    while (Date.now() < deadline) {
      const expr = `(function(){
        var f=document.querySelector('iframe');
        var mask=document.getElementById('mask');
        var out={iframe:!!f, iframeSrc:f?f.src:'', mask:mask?mask.style.display:'', video:false,
          readyState:-1, width:0, height:0, paused:null, currentTime:0, error:''};
        if(f){try{
          var d=f.contentDocument;
          if(!d){out.error='iframe contentDocument unavailable';return JSON.stringify(out);}
          var v=d.querySelector('video');
          if(v){out.video=true;out.readyState=v.readyState;out.width=v.videoWidth;
            out.height=v.videoHeight;out.paused=v.paused;out.currentTime=v.currentTime;}
        }catch(e){out.error=String(e);}}
        return JSON.stringify(out);
      })()`;
      const r = await rpc(ws, 2, 'Runtime.evaluate', { expression: expr, returnByValue: true, userGesture: true });
      const raw = r.result && r.result.value;
      if (raw) {
        last = JSON.parse(raw);
        if (last.video && last.readyState >= 2 && last.width > 0 && last.height > 0) {
          console.log(JSON.stringify({ ok: true, playUrl, elapsedSec: Math.round((Date.now() - (deadline - timeoutSec * 1000)) / 1000), state: last }));
          process.exitCode = 0;
          return;
        }
        if (last.video && last.paused) {
          try {
            await rpc(ws, 3, 'Runtime.evaluate', {
              expression: `(function(){var f=document.querySelector('iframe');var v=f&&f.contentDocument&&f.contentDocument.querySelector('video');if(v){v.play&&v.play();return true;}return false;})()`,
              returnByValue: true,
              userGesture: true
            });
          } catch (_) {}
        }
        process.stdout.write(`waiting: readyState=${last.readyState} ${last.width}x${last.height} mask=${last.mask} ${last.error || ''}\n`);
      }
      await sleep(2000);
    }
    console.error(JSON.stringify({ ok: false, playUrl, timeoutSec, last }));
    process.exitCode = 2;
  } catch (e) {
    console.error(JSON.stringify({ ok: false, playUrl, error: String(e) }));
    process.exitCode = 2;
  } finally {
    try { if (ws) ws.close(); } catch (_) {}
    try { proc.kill(); } catch (_) {}
    setTimeout(() => {
      try { fs.rmSync(profile, { recursive: true, force: true }); } catch (_) {}
    }, 1000);
  }
})();
