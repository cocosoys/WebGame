// 通用 RCON 客户端：node tools/rcon.js "list"
// 只连一次、发一条命令、打印回包后退出（不会像 rcon-stop.js 那样顺手 stop）。
const net = require('net');
const host = '127.0.0.1';
const port = 25584;
const password = 'webgame123';
const command = process.argv[2] || 'list';

const sock = net.createConnection({ host, port });
sock.setTimeout(8000);
let buf = Buffer.alloc(0);
let authed = false;
let done = false;

function packet(id, type, body) {
  const payload = Buffer.from(body, 'utf8');
  const pkt = Buffer.alloc(4 + 4 + 4 + payload.length + 2);
  pkt.writeInt32LE(pkt.length - 4, 0);
  pkt.writeInt32LE(id, 4);
  pkt.writeInt32LE(type, 8);
  payload.copy(pkt, 12);
  pkt.writeUInt8(0, 12 + payload.length);
  pkt.writeUInt8(0, 13 + payload.length);
  return pkt;
}

sock.on('connect', () => sock.write(packet(1, 3, password)));

sock.on('data', chunk => {
  buf = Buffer.concat([buf, chunk]);
  while (buf.length >= 4) {
    const len = buf.readInt32LE(0);
    if (len < 10 || buf.length < len + 4) break;
    const id = buf.readInt32LE(4);
    const body = buf.subarray(12, 4 + len - 2).toString('utf8');
    buf = buf.subarray(4 + len);
    if (!authed) {
      if (id === -1) { console.error('RCON auth failed'); process.exit(2); }
      authed = true;
      sock.write(packet(2, 2, command));
      continue;
    }
    console.log(body);
    done = true;
    sock.end();
    setTimeout(() => process.exit(0), 50);
  }
});

sock.on('timeout', () => { console.error('RCON timeout'); process.exit(3); });
sock.on('error', e => { console.error('RCON error: ' + e.message); process.exit(4); });
setTimeout(() => { if (!done) { console.error('RCON no reply'); process.exit(5); } }, 9000);
