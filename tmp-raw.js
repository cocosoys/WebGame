const net=require('net');
function raw(referer,label){return new Promise(res=>{const s=net.createConnection({host:'127.0.0.1',port:25574});let b='';const t=Date.now();
 const req=["GET /eagler HTTP/1.1","Host: 127.0.0.1:25574","Upgrade: websocket","Connection: Upgrade","Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==","Sec-WebSocket-Version: 13",referer?("Referer: "+referer):null,"Origin: http://127.0.0.1:25574",""].filter(Boolean).join("\r\n");
 s.write(req);s.on('data',d=>{b+=d.toString('latin1');if(b.indexOf('\r\n\r\n')>0){console.log(JSON.stringify({label,ms:Date.now()-t,status:b.split('\r\n')[0],server:(b.match(/Server: .*/i)||[''])[0],snippet:b.split('\r\n\r\n')[1]?b.split('\r\n\r\n')[1].slice(0,80):''}));s.destroy();res();}});
 s.on('error',e=>{console.log(JSON.stringify({label,err:e.code}));res();});
 setTimeout(()=>{if(!b){console.log(JSON.stringify({label,timeout:true}));s.destroy();res();}},8000);});}
(async()=>{
 await raw('http://127.0.0.1:25574/web/plugins/WebGame/eagler/1/index.html','ref=/eagler/1/');
 await raw('http://127.0.0.1:25574/web/plugins/WebGame/eagler/1.12.2/index.html','ref=/eagler/1.12.2/');
 await raw('http://192.168.59.129:25574/web/plugins/WebGame/eagler/9/index.html','ref=/eagler/9/(不存在的版本)');
 await raw(null,'无 Referer');
 process.exit(0);})();
