const WebSocket = require('ws');
const url = 'wss://192.168.59.129:25574/eagler';
const ws = new WebSocket(url, { rejectUnauthorized: false });
ws.on('open', () => {
  console.log('OPEN', url);
  // op=CLIENT_VERSION(1), legacy=2, protCount=1, prot=4, gameCount=1, game=340,
  // brand="web", ver="1.0", auth=false
  const p = Buffer.from([0x01, 2, 0,1, 0,4, 0,1, 0x01,0x54, 3, 0x77,0x65,0x62, 3, 0x31,0x2e,0x30, 0]);
  ws.send(p, { binary: true });
});
ws.on('message', (data, isBinary) => {
  console.log('MESSAGE', isBinary, data.length, data.toString('hex').slice(0, 120));
  if (data.length && data[0] === 0x02) {
    console.log('SERVER_VERSION', data.toString('hex'));
  }
});
ws.on('error', e => console.log('ERROR', e.message));
ws.on('close', (c, r) => console.log('CLOSE', c, r.toString()));
setTimeout(() => { console.log('TIMEOUT'); ws.close(); }, 8000);
