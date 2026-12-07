const http=require('http');
http.get({host:'127.0.0.1',port:25574,path:'/web/plugins/WebGame/eagler/1/',timeout:8000},res=>{
 let b='';res.setEncoding('utf8');res.on('data',d=>b+=d);res.on('end',()=>{console.log('STATUS',res.statusCode);console.log(b);});
}).on('error',e=>console.log('ERR',e.message));
