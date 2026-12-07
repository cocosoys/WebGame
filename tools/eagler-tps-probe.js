// 量化"喂 31MB 客户端页会不会拖慢主线程"：空闲 tps vs 下载中 tps，并测一条 eagler 握手在下载中的耗时。
const net = require('net');
const http = require('http');
const WebSocket = require('ws');

const HOST = '127.0.0.1', PORT = 25574;
const t0 = () => process.hrtime.bigint();
const ms = a => Number((process.hrtime.bigint() - a) / 1000000n);

function rcon(cmd, timeout = 15000) {
  return new Promise((resolve, reject) => {
    const s = net.createConnection({ host: HOST, port: 25584 });
    s.setTimeout(timeout);
    let buf = Buffer.alloc(0), authed = false;
    const pkt = (id, type, body) => {
      const p = Buffer.from(body, 'utf8');
      const b = Buffer.alloc(4 + 4 + 4 + p.length + 2);
      b.writeInt32LE(b.length - 4, 0); b.writeInt32LE(id, 4); b.writeInt32LE(type, 8);
      p.copy(b, 12); b.writeUInt8(0, 12 + p.length); b.writeUInt8(0, 13 + p.length);
      return b;
    };
    const done = v => { try { s.end(); } catch (_) {} resolve(v); };
    s.on('connect', () => s.write(pkt(1, 3, 'webgame123')));
    s.on('data', c => {
      buf = Buffer.concat([buf, c]);
      while (buf.length >= 4) {
        const len = buf.readInt32LE(0);
        if (buf.length < len + 4) break;
        const id = buf.readInt32LE(4);
        const body = buf.subarray(12, 4 + len - 2).toString('utf8');
        buf = buf.subarray(4 + len);
        if (!authed) { if (id === -1) return reject(new Error('rcon auth failed')); authed = true; s.write(pkt(2, 2, cmd)); continue; }
        return done(body.replace(/\u00a7./g, '').trim());
      }
    });
    s.on('timeout', () => done('<rcon timeout>'));
    s.on('error', e => reject(e));
  });
}

const download = path => new Promise(resolve => {
  const s = t0(); let n = 0;
  const req = http.get({ host: HOST, port: PORT, path, timeout: 120000 }, res => {
    res.on('data', d => n += d.length);
    res.on('end', () => resolve({ bytes: n, ms: ms(s) }));
  });
  req.on('error', e => resolve({ err: e.code, bytes: n, ms: ms(s) }));
});

const wsOnce = label => new Promise(resolve => {
  const s = t0();
  const ws = new WebSocket(`ws://${HOST}:${PORT}/eagler`, {
    headers: { Referer: 'http://127.0.0.1:25574/web/plugins/WebGame/eagler/1/index.html', Origin: 'http://127.0.0.1:25574' },
    handshakeTimeout: 30000,
  });
  let settled = false;
  const done = o => { if (settled) return; settled = true; try { ws.terminate(); } catch (_) {} resolve(Object.assign({ label, ms: ms(s) }, o)); };
  ws.on('open', () => done({ opened: true }));
  ws.on('unexpected-response', (q, r) => done({ opened: false, status: r.statusCode }));
  ws.on('error', e => done({ opened: false, err: e.message }));
  setTimeout(() => done({ opened: false, err: 'TIMEOUT' }), 30000);
});

(async () => {
  console.log('空闲 tps =', JSON.stringify(await rcon('tps')));
  console.log('空闲握手 =', JSON.stringify(await wsOnce('idle')));

  const dl = download('/web/plugins/WebGame/eagler/1/index.html');
  await new Promise(r => setTimeout(r, 200));
  const tpsBusy = [];
  const wsb = [];
  for (let i = 0; i < 3; i++) { tpsBusy.push(await rcon('tps')); wsb.push(await wsOnce('busy#' + (i + 1))); }
  const d = await dl;
  console.log('下载中 tps =', JSON.stringify(tpsBusy));
  wsb.forEach(x => console.log('下载中握手 =', JSON.stringify(x)));
  console.log('下载 =', JSON.stringify(d));
  console.log('下载后 tps =', JSON.stringify(await rcon('tps')));
  process.exit(0);
})();
