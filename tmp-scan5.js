const fs=require('fs');
const s=fs.readFileSync('C:/Users/user/Desktop/server-1.12.2/plugins/WebGame/packages/eagler/1/index.html','utf8');
for (const k of ['crash-reports','latest.log','logs/','"logs"','crash_report','crash-report','screenshot','options.txt','servers.dat','level.dat','.dat']) {
  const n=(s.match(new RegExp(k.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'),'g'))||[]).length;
  console.log(JSON.stringify(k), '=', n);
}
function ctx(re,n){const out=[];let m;const r=new RegExp(re,'g');while((m=r.exec(s))&&out.length<n){out.push(s.slice(Math.max(0,m.index-80),m.index+80).replace(/\s+/g,' '));}return out;}
console.log('=== crash-reports 片段 ==='); ctx('crash-reports',4).forEach(x=>console.log(x));
console.log('=== "/logs" 片段 ==='); ctx('logs[/\\\\]',4).forEach(x=>console.log(x));
