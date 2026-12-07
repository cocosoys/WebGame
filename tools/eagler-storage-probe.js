// Eagler 客户端"运行时到底往浏览器里写了什么"探针。
// 用一次性 profile 打开 /web/plugins/WebGame/eagler/1/?user=StorageProbe，
// 等客户端初始化完，读出 localStorage / IndexedDB / CacheStorage 的真实内容，
// 然后把 profile 目录里落盘的库文件列出来（这就是"文件保存位置"的物证）。
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const { spawn } = require('child_process');
const WebSocket = require('ws');

const PAGE = 'http://127.0.0.1:25574/web/plugins/WebGame/eagler/1/?user=StorageProbe';
const PORT = 9471;
const browser = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'eagler-storage-'));
const sleep = ms => new Promise(r => setTimeout(r, ms));

const proc = spawn(browser, [
  `--remote-debugging-port=${PORT}`, `--user-data-dir=${profileDir}`,
  '--no-first-run', '--no-default-browser-check', '--window-size=1280,800',
  '--autoplay-policy=no-user-gesture-required', 'about:blank',
], { stdio: 'ignore', windowsHide: true });

(async () => {
  let page;
  for (let i = 0; i < 120; i++) {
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
  const evalJs = async (e) => {
    const r = await send('Runtime.evaluate', { expression: e, returnByValue: true, awaitPromise: true });
    if (r.result && r.result.exceptionDetails) return { __err: r.result.exceptionDetails.text };
    return r.result && r.result.result ? r.result.result.value : undefined;
  };

  await send('Runtime.enable'); await send('Page.enable');
  await send('Page.navigate', { url: PAGE });
  console.log('profile =', profileDir);
  await sleep(8000);

  // 客户端初始化会 reload 一次（写 profile 后），等它稳定
  for (let i = 0; i < 20; i++) {
    const ready = await evalJs("document.readyState==='complete' && !!document.getElementById('game_frame')");
    if (ready) break;
    await sleep(1000);
  }
  await sleep(15000);

  const out = await evalJs(`(async function(){
    const r = {};
    r.url = location.href;
    r.ls = [];
    for (let i=0;i<localStorage.length;i++){ const k=localStorage.key(i); const v=localStorage.getItem(k)||''; r.ls.push([k, v.length]); }
    r.dbs = [];
    try {
      const dbs = await indexedDB.databases();
      for (const d of dbs) {
        const stores = await new Promise(function(res){
          const req = indexedDB.open(d.name);
          req.onsuccess = function(){ const db=req.result; res([...db.objectStoreNames]); db.close(); };
          req.onerror = function(){ res(['<open error>']); };
        });
        r.dbs.push({name: d.name, version: d.version, stores: stores});
      }
    } catch(e) { r.dbsErr = String(e); }
    try { r.caches = await caches.keys(); } catch(e) { r.cachesErr = String(e); }
    try { const est = await navigator.storage.estimate(); r.usage = est.usage; r.quota = est.quota; } catch(e) {}
    try { const regs = await navigator.serviceWorker.getRegistrations(); r.sw = regs.map(x=>x.scope); } catch(e) { r.swErr=String(e); }
    return r;
  })()`);
  console.log(JSON.stringify(out, null, 1));

  // virtualization：这库里到底放了什么键（EaglercraftX 把 options/worlds 都放这）
  const keys = await evalJs(`(async function(){
    const dbs = await indexedDB.databases();
    if (!dbs.length) return [];
    const rows = await new Promise(function(res){
      const req = indexedDB.open(dbs[0].name);
      req.onsuccess = function(){
        const db = req.result;
        const tx = db.transaction([...db.objectStoreNames], 'readonly');
        const st = tx.objectStore([...db.objectStoreNames][0]);
        const all = st.getAllKeys();
        all.onsuccess = function(){ res(all.result.map(String)); };
        all.onerror = function(){ res(['<getAllKeys error>']); };
        tx.oncomplete = function(){ db.close(); };
      };
      req.onerror = function(){ res(['<open error>']); };
    });
    return rows;
  })()`);
  console.log('IndexedDB keys =', JSON.stringify(keys));


  try { proc.kill(); } catch (_) {}
  await sleep(2500);

  // profile 里真实落盘的文件
  const walk = (dir, depth) => {
    if (depth > 3) return [];
    let items = [];
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      const p = path.join(dir, e.name);
      if (e.isDirectory()) items = items.concat(walk(p, depth + 1));
      else items.push(p);
    }
    return items;
  };
  const files = walk(profileDir, 0)
    .map(p => [path.relative(profileDir, p), fs.statSync(p).size])
    .filter(([rel]) => /Local Storage|IndexedDB|Cache|Session Storage|Web Data|History/i.test(rel))
    .sort((a, b) => b[1] - a[1]);
  console.log('--- profile 落盘文件（Storage 相关，按大小）---');
  for (const [rel, size] of files.slice(0, 40)) console.log(String(size).padStart(10), rel);
  process.exit(0);
})().catch(e => { console.error('PROBE ERROR', e); try { proc.kill(); } catch (_) {} process.exit(1); });
