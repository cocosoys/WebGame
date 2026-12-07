const http=require('http');
const req=http.get({host:'127.0.0.1',port:25574,path:'/web/plugins/WebGame/eagler/1/index.html',timeout:20000},res=>{
 console.log(JSON.stringify(res.headers,null,1));
 let n=0;res.on('data',d=>n+=d.length);res.on('end',()=>{console.log('wire bytes',n);});
 res.destroy();
});
req.on('error',e=>console.log('ERR',e.message));
