// 云游戏包装页「F11 式全屏」实测探针。
//
// 用法：node cloud-fullscreen-probe.js <playUrl> [--keep]
//   playUrl  形如 /web/plugins/WebGame/cloud/1/play/?s=s-xxxx
//
// 做三件事并打印证据：
//   1. 打开包装页，等遮罩揭开（玩家真的进服）；
//   2. 点击右下角「全屏」按钮，读 document.fullscreenElement + 截图；
//   3. 再点一次退出全屏，读回状态。
// 期间把控制台里的关键行（matchHostDisplay / dr, / hostDisplayResult）打出来，
// 这是"云机到底有没有跟着改分辨率"的唯一直接证据。
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { spawn } = require('child_process');
const WebSocket = require('ws');

const playUrl = process.argv[2];
if (!playUrl) throw new Error('usage: node cloud-fullscreen-probe.js <playUrl> [--keep]');
const keep = process.argv.includes('--keep');
const origin = 'http://127.0.0.1:25574';
const port = 9451;
const browser = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'cloud-fs-'));
const shotDir = path.join(__dirname, 'shots');
fs.mkdirSync(shotDir, { recursive: true });

const proc = spawn(browser, [
  `--remote-debugging-port=${port}`,
  `--user-data-dir=${profileDir}`,
  '--no-first-run',
  '--no-default-browser-check',
  '--window-size=1600,900',
  '--autoplay-policy=no-user-gesture-required',
  'about:blank',
], { stdio: 'ignore', windowsHide: true });

const getJson = url => new Promise((resolve, reject) => {
  http.get(url, res => {
    let body = '';
    res.on('data', d => { body += d; });
    res.on('end', () => { try { resolve(JSON.parse(body)); } catch (e) { reject(e); } });
  }).on('error', reject);
});
const sleep = ms => new Promise(r => setTimeout(r, ms));

// 云机 health：display_*/window/stream 尺寸是"全屏到底有没有落到远控端"的硬证据
const https = require('https');
const health = () => new Promise((resolve, reject) => {
  const req = https.get({
    host: '192.168.59.130', port: 8080, path: '/api/v1/health', rejectUnauthorized: false, timeout: 15000,
    headers: { Authorization: 'Bearer wHUTup98pWezQyJjAhPZquutLGubdWAu' },
  }, res => {
    let body = '';
    res.on('data', d => { body += d; });
    res.on('end', () => {
      try {
        const j = JSON.parse(body);
        resolve({
          model: j.game && j.game.display_model,
          cfg: j.game ? [j.game.display_width, j.game.display_height] : null,
          win: j.game && j.game.window ? [j.game.window.width, j.game.window.height, j.game.window.x, j.game.window.y] : null,
          stream: j.stream ? [j.stream.width, j.stream.height, j.stream.active] : null,
        });
      } catch (e) { reject(e); }
    });
  });
  req.on('error', reject);
});
const logHealth = async tag => {
  try { console.log(`[health:${tag}]`, JSON.stringify(await health())); }
  catch (e) { console.log(`[health:${tag}] ERR`, e.message); }
};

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
  const notes = [];
  ws.on('message', raw => {
    let m; try { m = JSON.parse(String(raw)); } catch (_) { return; }
    if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); return; }
    if (m.method === 'Runtime.exceptionThrown') {
      console.log('[exception]', m.params.exceptionDetails?.text || '', m.params.exceptionDetails?.exception?.description || '');
      return;
    }
    if (m.method === 'Log.entryAdded') {
      console.log('[log]', m.params.entry?.level || '', m.params.entry?.text || '');
      return;
    }
    if (m.method !== 'Runtime.consoleAPICalled') return;
    const text = (m.params.args || []).map(a => a.value ?? a.description ?? '').join(' ');
    // 只留与"远控分辨率/全屏"相关的行，避免刷屏
    if (/matchHostDisplay|host display|dr,|display_resolution|fullscreen|Fullscreen|Asking the host/.test(text)) {
      notes.push(text);
      console.log('[console]', text);
    }
  });
  const send = (method, params) => new Promise(resolve => {
    const id = ++nextId;
    pending.set(id, resolve);
    ws.send(JSON.stringify({ id, method, params: params || {} }));
  });
  const evalJs = async expr => {
    const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true });
    return r.result && r.result.result ? r.result.result.value : undefined;
  };
  // userGesture=true 让 evaluate 带上"用户激活"，等价于真点一下：
  // 浏览器只允许在用户手势里 requestFullscreen，用它可以区分"代码没跑"和"被拒"
  const evalUser = async expr => {
    const r = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true, userGesture: true });
    return r.result && r.result.result ? r.result.result.value : undefined;
  };
  const waitReady = async timeoutMs => {
    const t0 = Date.now();
    while (Date.now() - t0 < timeoutMs) {
      const hidden = await evalJs("(function(){var m=document.getElementById('mask');return !!m && getComputedStyle(m).display==='none';})()");
      if (hidden) return true;
      await sleep(1000);
    }
    return false;
  };

  await send('Runtime.enable');
  await send('Log.enable');
  await send('Page.enable');
  await send('Page.navigate', { url: origin + playUrl });
  await sleep(1500);

  console.log('等待画面揭开（玩家进服）…');
  const ready = await waitReady(240000);
  console.log('reveal =', ready);
  await logHealth('before-fullscreen');

  const shot1 = path.join(shotDir, 'fs-before.png');
  const r1 = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(shot1, Buffer.from(r1.result.data, 'base64'));

  const box = await evalJs("(function(){var b=document.getElementById('fs');var r=b.getBoundingClientRect();return [r.left+r.width/2, r.top+r.height/2];})()");
  console.log('fs button center =', box);
  // 全屏要"用户激活 + 文档有焦点"：无头/后台窗口里 CDP 合成点击常常被拒（TypeError: not granted），
  // 这里显式把页面顶到前台并开启焦点模拟
  await send('Emulation.setFocusEmulationEnabled', { enabled: true });
  await send('Page.bringToFront');
  await sleep(400);
  for (const type of ['mousePressed', 'mouseReleased']) {
    await send('Input.dispatchMouseEvent', { type, x: box[0], y: box[1], button: 'left', clickCount: 1 });
  }
  await sleep(4500);

  const inFs = await evalJs("(function(){return !!(document.fullscreenElement||document.webkitFullscreenElement);})()");
  let inFs2 = inFs;
  if (!inFs) {
    // CDP 的合成鼠标事件不一定算"用户激活"，用带 userGesture 的求值再试一次
    console.log('click 未进全屏，改用 userGesture 调用 toggleFs：', await evalUser("typeof toggleFs"));
    console.log('fullscreenEnabled =', await evalJs("document.fullscreenEnabled"));
    const why = await evalUser("document.fullscreenElement? 'already' : document.documentElement.requestFullscreen().then(function(){return 'ok'},function(e){return 'rejected:'+e.name+':'+e.message})");
    console.log('requestFullscreen =', why);
    await sleep(2500);
    inFs2 = await evalJs("(function(){return !!(document.fullscreenElement||document.webkitFullscreenElement);})()");
    console.log('fullscreenElement(after userGesture) =', inFs2);
  }
  const inner = await evalJs("(function(){var f=document.getElementById('v');try{return {w:f.clientWidth,h:f.clientHeight,innerFs:!!(f.contentWindow.document.fullscreenElement),href:f.contentWindow.location.href}}catch(e){return {err:String(e)}}})()");
  console.log('fullscreenElement =', inFs2, 'iframe box =', JSON.stringify(inner));
  if (inFs2) {
    await sleep(1200);
    const box2 = await evalJs("(function(){var f=document.getElementById('v');var r=f.getBoundingClientRect();return [Math.round(r.width),Math.round(r.height)];})()");
    console.log('iframe rect(fullscreen) =', JSON.stringify(box2));
    await logHealth('after-fullscreen');
  }
  const shot2 = path.join(shotDir, 'fs-in.png');
  const r2 = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(shot2, Buffer.from(r2.result.data, 'base64'));
  await sleep(2500);
  await logHealth('in-fullscreen');

  await sleep(2500);
  for (const type of ['mousePressed', 'mouseReleased']) {
    await send('Input.dispatchMouseEvent', { type, x: box[0], y: box[1], button: 'left', clickCount: 1 });
  }
  await sleep(2500);
  const outFs = await evalJs("(function(){return !!(document.fullscreenElement||document.webkitFullscreenElement);})()");
  console.log('after second click fullscreenElement =', outFs);
  const shot3 = path.join(shotDir, 'fs-out.png');
  const r3 = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(shot3, Buffer.from(r3.result.data, 'base64'));
  await logHealth('after-exit');

  console.log('screenshots =', shot1, shot2, shot3);
  if (!keep) { try { proc.kill(); } catch (_) {} }
  ws.close();
  process.exit(0);
})().catch(e => { console.error('PROBE ERROR', e); try { proc.kill(); } catch (_) {} process.exit(1); });
