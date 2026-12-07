const fs=require('fs');
const s=fs.readFileSync('C:/Users/user/Desktop/server-1.12.2/plugins/WebGame/packages/eagler/1/index.html','utf8');
const re=/handshake/gi; let m; let i=0;
while((m=re.exec(s))&&i<20){ i++; console.log('#'+i, s.slice(Math.max(0,m.index-110), m.index+110).replace(/\s+/g,' ')); }
console.log('---- "timed out" ----');
const re2=/timed out/gi; i=0;
while((m=re2.exec(s))&&i<12){ i++; console.log('#'+i, s.slice(Math.max(0,m.index-90), m.index+60).replace(/\s+/g,' ')); }
