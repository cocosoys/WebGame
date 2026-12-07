const fs=require('fs');
const s=fs.readFileSync('C:/Users/user/Desktop/server-1.12.2/plugins/WebGame/packages/eagler/1/index.html','utf8');
const set=new Set();
let re=/_eaglercraft_1\.12[^\s"'`;),}\]]{0,24}/g, m;
while((m=re.exec(s))) set.add(m[0]);
console.log('suffixes:', [...set].slice(0,40));
// localStorage 调用片段
const calls=(s.match(/localStorage\.[a-zA-Z]+\([^)]{0,40}/g)||[]).slice(0,20);
console.log('--- localStorage 调用 ---'); calls.forEach(c=>console.log(c.replace(/\s+/g,' ')));
// 存档路径线索
const w=(s.match(/[^"'`;]{0,40}worlds[^"'`;]{0,40}/g)||[]).slice(0,8);
console.log('--- worlds 片段 ---'); w.forEach(x=>console.log(x.replace(/\s+/g,' ')));
