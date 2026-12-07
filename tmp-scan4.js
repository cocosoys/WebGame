const fs=require('fs');
const s=fs.readFileSync('C:/Users/user/Desktop/server-1.12.2/plugins/WebGame/packages/eagler/1/index.html','utf8');
const pats=['\\.p\\b','\\.s\\b','settings','options\\.txt','localStorage'];
function ctx(re,n){const out=[];let m;const r=new RegExp(re,'g');while((m=r.exec(s))&&out.length<n){out.push(s.slice(Math.max(0,m.index-70),m.index+70).replace(/\s+/g,' '));}return out;}
console.log('=== .p 片段 ==='); ctx('\\"\\.p\\"',4).forEach(x=>console.log(x));
console.log('=== settings 片段 ==='); ctx('settings[A-Za-z]{0,12}',6).forEach(x=>console.log(x));
console.log('=== localStorage 片段 ==='); ctx('localStorage',6).forEach(x=>console.log(x));
