const zlib = require('zlib');
function nbtString(s) {
  const b = Buffer.from(s, 'utf8');
  const out = Buffer.alloc(b.length + 2);
  out.writeUInt16BE(s.length, 0); // bootstrap uses JS string length, ASCII names only
  b.copy(out, 2);
  return out;
}
function intBE(v) { const b = Buffer.alloc(4); b.writeInt32BE(v, 0); return b; }
function nbtName(tag, name, payload) {
  const nb = Buffer.from(name, 'utf8');
  const out = Buffer.alloc(1 + nb.length + 2 + payload.length);
  out[0] = tag;
  out.writeUInt16BE(name.length, 1);
  nb.copy(out, 3);
  payload.copy(out, 3 + nb.length);
  return out;
}
const u = process.argv[2] || 'CertTest';
const parts = [
  Buffer.from([10, 0, 0]),
  nbtName(9, 'capes', Buffer.concat([Buffer.from([0]), intBE(0)])),
  nbtName(3, 'presetCape', intBE(0)),
  nbtName(3, 'customCape', intBE(-1)),
  nbtName(9, 'skins', Buffer.concat([Buffer.from([0]), intBE(0)])),
  nbtName(8, 'username', nbtString(u)),
  nbtName(3, 'presetSkin', intBE(0)),
  nbtName(3, 'customSkin', intBE(-1)),
  Buffer.from([0])
];
const raw = Buffer.concat(parts);
console.log(zlib.gzipSync(raw).toString('base64'));
