const fs = require('fs');
const s = fs.readFileSync('C:/Users/user/Desktop/server-1.12.2/plugins/WebGame/packages/eagler/1/index.html', 'utf8');
const re = /.{0,120}\/eagler.{0,120}/g;
let m, n = 0;
while ((m = re.exec(s)) && n < 30) {
  console.log(m[0]);
  n++;
}
