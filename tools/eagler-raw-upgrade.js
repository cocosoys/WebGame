const net = require('net');
const reqs = [
  { label: 'sub /eagler/1', path: '/eagler/1', referer: null },
  { label: 'sub /eagler/2', path: '/eagler/2', referer: null },
  { label: 'sub /eagler/1122(alias)', path: '/eagler/1122', referer: null },
  { label: 'sub /eagler/test(alias)', path: '/eagler/test', referer: null },
  { label: 'bare + referer 1.12.2', path: '/eagler', referer: 'http://127.0.0.1:25574/web/plugins/WebGame/eagler/1.12.2/' },
  { label: 'bare + referer 99', path: '/eagler', referer: 'http://127.0.0.1:25574/web/plugins/WebGame/eagler/99/' },
];
function one(r) {
  return new Promise(res => {
    const t0 = Date.now();
    const s = net.createConnection({ host: '127.0.0.1', port: 25574 });
    let buf = ''; let done = false;
    const lines = ['GET ' + r.path + ' HTTP/1.1', 'Host: 127.0.0.1:25574', 'Upgrade: websocket',
      'Connection: Upgrade', 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==',
      'Sec-WebSocket-Version: 13', 'Origin: http://127.0.0.1:25574'];
    if (r.referer) lines.push('Referer: ' + r.referer);
    s.write(lines.join('\r\n') + '\r\n\r\n');
    s.setTimeout(5000);
    function finish() {
      if (done) return; done = true;
      console.log(r.label, '=>', (Date.now() - t0) + 'ms', (buf.split('\r\n')[0] || '(empty)'));
      s.destroy(); res();
    }
    s.on('data', d => { buf += d.toString('latin1'); if (buf.indexOf('\r\n\r\n') > 0) finish(); });
    s.on('timeout', finish);
    s.on('error', e => { console.log(r.label, 'ERR', e.message); s.destroy(); res(); });
  });
}
(async () => { for (const r of reqs) await one(r); })();
