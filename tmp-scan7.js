const fs=require('fs');
const s=fs.readFileSync('C:/Users/user/Desktop/server-1.12.2/plugins/WebGame/packages/eagler/1/index.html','utf8');
const i=s.indexOf('Handshake timed out');
console.log(JSON.stringify(s.slice(i-700,i+200)));
const keys=['connect.failed','connect.timeout','connect.fail','handshakeTimeout'];
for(const k of keys){ const n=(s.match(new RegExp(k.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'),'g'))||[]).length; console.log(k,'=',n); }
const j=s.indexOf('connect.failed');
console.log('--- connect.failed 前后 ---');
console.log(JSON.stringify(s.slice(j-300,j+300)));
