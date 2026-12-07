const fs=require('fs');
const s=fs.readFileSync('C:/Users/user/Desktop/server-1.12.2/plugins/WebGame/packages/eagler/1/index.html','utf8');
for (const k of ['options.txt','servers.dat','saves/','worlds','resourcepacks','PlatformFilesystem','filesystem','eaglercraftX','crash']) {
  const n=(s.match(new RegExp(k.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'),'g'))||[]).length;
  console.log(k, '=', n);
}
const m=s.match(/indexedDB[^;]{0,200}/g)||[];
console.log('--- indexedDB 片段 ---'); m.slice(0,6).forEach(x=>console.log(x.replace(/\s+/g,' ').slice(0,200)));
