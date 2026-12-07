// Eagler 握手体检：先看页面 URL 现在是什么状态，再按不同 Referer 试 WS 升级。
const http = require('http');
const https = require('https');
const WebSocket = require('ws');

const HOST = '127.0.0.1', PORT = 25574;
const t0 = () => process.hrtime.bigint();
const ms = a => Number((process.hrtime.bigint() - a) / 1000000n);

const get = (path) => new Promise(resolve => {
  const s = t0();
  const req = http.get({ host: HOST, port: PORT, path, timeout: 20000 }, res => {
    let n = 0, head = '';
    res.on('data', d => { n += d.length; if (head.length < 400) head += d.slice(0, 200).toString('utf8'); });
    res.on('end', () => resolve({ path, status: res.statusCode, bytes: n, ms: ms(s), loc: res.headers.location || '', head: head.replace(/\s+/g, ' ').slice(0, 160) }));
  });
  req.on('timeout', () => { req.destroy(); resolve({ path, status: 'TIMEOUT', bytes: 0, ms: ms(s) }); });
  req.on('error', e => resolve({ path, status: 'ERR ' + e.code, bytes: 0, ms: ms(s) }));
});

const wsTest = (label, url, headers, opts) => new Promise(resolve => {
  const s = t0();
  const ws = new WebSocket(url, opts || { headers, rejectUnauthorized: false, handshakeTimeout: 12000 });
  let first = null;
  const done = (result) => { try { ws.terminate(); } catch (_) {} resolve(Object.assign({ label, url }, result)); };
  ws.on('open', () => { });
  ws.on('message', d => {
    if (first) return;
    const buf = Buffer.from(d);
    first = buf.slice(0, 24).toString('hex');
    setTimeout(() => done({ open: true, firstMsgMs: ms(s), firstPacket: first }), 1200);
  });
  ws.on('unexpected-response', (req, res) => {
    let b = '';
    res.on('data', d => { if (b.length < 200) b += d.toString('utf8'); });
    res.on('end', () => done({ open: false, status: res.statusCode, ms: ms(s), body: b.replace(/\s+/g, ' ').slice(0, 120) }));
  });
  ws.on('error', e => done({ open: false, err: e.message }));
  setTimeout(() => { if (!first) done({ open: false, err: 'no first frame in 12s' }); }, 12000);
});

(async () => {
  console.log('=== 页面可达性 ===');
  for (const p of [
    '/web/plugins/WebGame/eagler/',
    '/web/plugins/WebGame/eagler/1/',
    '/web/plugins/WebGame/eagler/1/index.html',
    '/web/plugins/WebGame/eagler/1.12.2/',
    '/web/plugins/WebGame/eagler/2/',
    '/cloud/client/eagler/1/',
    '/cloud/client/eagler/',
  ]) console.log(JSON.stringify(await get(p)));

  console.log('=== WS 升级（ws://127.0.0.1:25574/eagler）===');
  const ref = s => ({ Referer: `http://127.0.0.1:25574${s}`, Origin: 'http://127.0.0.1:25574' });
  const cases = [
    ['referer=/eagler/1/', '/eagler', ref('/web/plugins/WebGame/eagler/1/')],
    ['referer=/eagler/1/index.html', '/eagler', ref('/web/plugins/WebGame/eagler/1/index.html')],
    ['referer=/eagler/2/', '/eagler', ref('/web/plugins/WebGame/eagler/2/')],
    ['referer=/eagler/1.12.2/', '/eagler', ref('/web/plugins/WebGame/eagler/1.12.2/')],
    ['referer=/cloud/client/eagler/1/', '/eagler', ref('/cloud/client/eagler/1/')],
    ['无 Referer', '/eagler', {}],
    ['ws 子路径 /eagler/1', '/eagler/1', { Origin: 'http://127.0.0.1:25574' }],
  ];
  for (const [label, path, headers] of cases) {
    console.log(JSON.stringify(await wsTest(label, `ws://${HOST}:${PORT}${path}`, headers)));
  }

  console.log('=== WSS（192.168.59.129:25574/eagler，referer=/eagler/1/）===');
  console.log(JSON.stringify(await wsTest('wss 192.168.59.129', 'wss://192.168.59.129:25574/eagler',
    { Referer: 'https://192.168.59.129:25574/web/plugins/WebGame/eagler/1/', Origin: 'https://192.168.59.129:25574' },
    { rejectUnauthorized: false, handshakeTimeout: 12000 })));
  process.exit(0);
})();
