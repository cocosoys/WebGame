const fs=require('fs');
const s=fs.readFileSync('C:/Users/user/Desktop/server-1.12.2/plugins/WebGame/packages/eagler/1/index.html','utf8');
const grab=(re)=>{const set=new Set();let m;while((m=re.exec(s))){set.add(m[1]);}return [...set];};
console.log('localStorage keys:', JSON.stringify(grab(/localStorage\.(?:setItem|getItem)\(\s*["']([^"']+)["']/g),null,0));
console.log('indexedDB.open:', JSON.stringify(grab(/indexedDB\.open\(\s*["']([^"']+)["']/g)));
console.log('IDB request objStore:', JSON.stringify(grab(/objectStore\(\s*["']([^"']+)["']/g)));
console.log('caches.open:', JSON.stringify(grab(/caches\.open\(\s*["']([^"']+)["']/g)));
console.log('db names literal:', JSON.stringify(grab(/["'](_eaglercraft[A-Za-z0-9_.\-]*)["']/g)).slice(0,1200));
