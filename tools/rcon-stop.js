const net = require('net');
const host = '127.0.0.1';
const port = 25584;
const password = 'webgame123';

const sock = net.createConnection({ host, port });
sock.setTimeout(20000);
let buf = Buffer.alloc(0);
let authed = false;
let sentSave = false;
let sentStop = false;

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

sock.on('connect', () => {
  console.log('RCON connected');
  sock.write(packet(1, 3, password));
});

sock.on('data', chunk => {
  buf = Buffer.concat([buf, chunk]);
  while (buf.length >= 4) {
    const len = buf.readInt32LE(0);
    if (len < 10 || buf.length < len + 4) break;
    const id = buf.readInt32LE(4);
    const type = buf.readInt32LE(8);
    const body = buf.subarray(12, 4 + len - 2).toString('utf8');
    buf = buf.subarray(4 + len);
    console.log(`RCON id=${id} type=${type} body=${body}`);
    if (!authed) {
      if (id === -1) { console.error('RCON auth failed'); process.exit(2); }
      authed = true;
      sock.write(packet(2, 2, 'save-all'));
      sentSave = true;
      return;
    }
    if (sentSave && !sentStop) {
      sentStop = true;
      setTimeout(() => {
        sock.write(packet(3, 2, 'stop'));
        console.log('stop sent');
        setTimeout(() => { sock.end(); }, 1000);
      }, 3000);
    }
  }
});

sock.on('timeout', () => { console.error('RCON timeout'); process.exit(3); });
sock.on('error', e => { console.error('RCON error', e.message); process.exit(4); });
setTimeout(() => { console.log('done'); process.exit(0); }, 25000);
