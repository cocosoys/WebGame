// 握手耗时实测：正常情况 vs 同时在下 31MB 客户端页（模拟"边加载边连"）
const http = require('http');
const t0 = () => process.hrtime.bigint();
const ms = a => Number((process.hrtime.bigint() - a) / 1000000n);
const WebSocket = require('ws');

const HOST = '127.0.0.1', PORT = 25574;
const REF = 'http://127.0.0.1:25574/web/plugins/WebGame/eagler/1/index.html?user=Probe';

const openOnce = (label) => new Promise(resolve => {
  const s = t0();
  const ws = new WebSocket(`ws://${HOST}:${PORT}/eagler`, { headers: { Referer: REF, Origin: 'http://127.0.0.1:25574' }, handshakeTimeout: 30000 });
  let settled = false;
  const done = o => { if (settled) return; settled = true; try { ws.terminate(); } catch (_) {} resolve(Object.assign({ label, ms: ms(s) }, o)); };
  ws.on('open', () => done({ opened: true }));
  ws.on('unexpected-response', (req, res) => done({ opened: false, status: res.statusCode }));
  ws.on('error', e => done({ opened: false, err: e.message }));
  setTimeout(() => done({ opened: false, err: 'TIMEOUT 30s' }), 30000);
});

// 后台拉 31MB 页面，制造"服务器正忙着喂大文件"的现场
function download(path) {
  return new Promise(resolve => {
    const s = t0(); let n = 0;
    const req = http.get({ host: HOST, port: PORT, path, timeout: 120000 }, res => {
      res.on('data', d => n += d.length);
      res.on('end', () => resolve({ bytes: n, ms: ms(s) }));
    });
    req.on('error', e => resolve({ err: e.code, bytes: n, ms: ms(s) }));
  });
}

(async () => {
  console.log('--- 空闲时连续 4 次升级 ---');
  for (let i = 0; i < 4; i++) console.log(JSON.stringify(await openOnce('idle#' + (i + 1))));

  console.log('--- 同时下载 31MB index.html 时的升级 ---');
  const dl = download('/web/plugins/WebGame/eagler/1/index.html');
  await new Promise(r => setTimeout(r, 150));
  const results = [];
  for (let i = 0; i < 3; i++) results.push(await openOnce('busy#' + (i + 1)));
  const d = await dl;
  results.forEach(r => console.log(JSON.stringify(r)));
  console.log('download =', JSON.stringify(d));
  process.exit(0);
})();
