const http=require('http');
function q(headers,label){return new Promise(r=>{const req=http.get({host:'127.0.0.1',port:25574,path:'/web/plugins/WebGame/eagler/1/index.html',headers,timeout:20000},res=>{let n=0;res.on('data',d=>n+=d.length);res.on('end',()=>{console.log(JSON.stringify({label,status:res.statusCode,bytes:n,enc:res.headers['content-encoding']||'-',cc:res.headers['cache-control']}));r();});res.on('error',()=>{console.log(JSON.stringify({label,status:res.statusCode,bytes:'(aborted)'}));r();});});
 req.on('error',e=>{console.log(JSON.stringify({label,err:e.message}));r();});});}
(async()=>{
 await q({},'第一次');
 await q({ 'If-None-Match':'"49447218071855e245e1abd95314ab08697116c44f9f6146e99529c89281c3bb"' },'带 If-None-Match');
 await q({ 'Accept-Encoding':'gzip, br' },'声明支持压缩');
 process.exit(0);})();
