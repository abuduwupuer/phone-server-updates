package main

// 玻璃拟态界面（与手机版一致风格）：深蓝极光渐变 + 半透明玻璃卡片 + 圆角柔光阴影
const glassCSS = `
*{box-sizing:border-box}
body{font-family:"Microsoft YaHei","PingFang SC",sans-serif;color:#eef4ff;margin:0;padding:28px 20px 40px;min-height:100vh;
background:radial-gradient(900px 600px at 15% -10%,rgba(56,130,246,.55),transparent 60%),
radial-gradient(800px 550px at 90% 0%,rgba(139,92,246,.45),transparent 60%),
radial-gradient(700px 600px at 50% 110%,rgba(6,182,212,.35),transparent 60%),
linear-gradient(160deg,#07122e 0%,#0a1a42 45%,#101b4d 100%);background-attachment:fixed}
.wrap{max-width:960px;margin:auto}
.card{background:linear-gradient(145deg,rgba(255,255,255,.13),rgba(255,255,255,.05));
border:1px solid rgba(255,255,255,.22);border-radius:24px;padding:24px;margin:16px 0;
backdrop-filter:blur(18px) saturate(150%);-webkit-backdrop-filter:blur(18px) saturate(150%);
box-shadow:0 18px 45px rgba(2,8,35,.45),inset 0 1px 0 rgba(255,255,255,.28)}
.card h3{margin:0 0 14px;font-size:19px;letter-spacing:.5px}
button{background:linear-gradient(135deg,#2f9bff,#2563eb 55%,#7c3aed);color:#fff;border:1px solid rgba(255,255,255,.35);
border-radius:14px;padding:11px 20px;font-size:15px;cursor:pointer;margin:4px;
box-shadow:0 8px 22px rgba(37,99,235,.45),inset 0 1px 0 rgba(255,255,255,.4);transition:.18s}
button:hover{transform:translateY(-1px);box-shadow:0 12px 28px rgba(37,99,235,.55),inset 0 1px 0 rgba(255,255,255,.45)}
button.gray{background:linear-gradient(145deg,rgba(255,255,255,.18),rgba(255,255,255,.07));box-shadow:0 6px 18px rgba(2,8,35,.35),inset 0 1px 0 rgba(255,255,255,.3)}
button.red{background:linear-gradient(135deg,#fb7185,#e11d48);box-shadow:0 8px 22px rgba(225,29,72,.4),inset 0 1px 0 rgba(255,255,255,.4)}
button.green{background:linear-gradient(135deg,#34d399,#059669);box-shadow:0 8px 22px rgba(5,150,105,.42),inset 0 1px 0 rgba(255,255,255,.4)}
input,select{padding:11px 14px;border-radius:14px;border:1px solid rgba(255,255,255,.28);margin:4px;
background:rgba(8,18,48,.45);color:#eef4ff;backdrop-filter:blur(10px);outline:none;font-size:15px}
input:focus{border-color:#38bdf8;box-shadow:0 0 0 3px rgba(56,189,248,.3)}
input::placeholder{color:#9db4dd}
input[type=file]{padding:9px 12px}
a{color:#7dd3fc;text-decoration:none}a:hover{text-decoration:underline}
.big{font-size:32px;font-weight:800;letter-spacing:1px;background:linear-gradient(90deg,#fff,#a5d8ff 55%,#c4b5fd);
-webkit-background-clip:text;background-clip:text;-webkit-text-fill-color:transparent}
.ok{color:#4ade80}.bad{color:#fda4af}.muted{color:#a9bde0;font-size:14px;line-height:1.7}
.tabs{display:flex;flex-wrap:wrap;gap:8px;padding:14px}
.tabs button{flex:1;min-width:110px;background:linear-gradient(145deg,rgba(255,255,255,.14),rgba(255,255,255,.05));
box-shadow:inset 0 1px 0 rgba(255,255,255,.28);border-radius:16px;padding:13px 10px}
.tabs button.on{background:linear-gradient(135deg,#0ea5e9,#2563eb 55%,#7c3aed);
box-shadow:0 10px 26px rgba(37,99,235,.55),inset 0 1px 0 rgba(255,255,255,.45)}
pre{background:rgba(5,12,36,.55);border:1px solid rgba(255,255,255,.16);border-radius:16px;padding:16px;
max-height:320px;overflow:auto;font-size:13px;white-space:pre-wrap;line-height:1.7}
.row{display:flex;flex-wrap:wrap;gap:14px}
.stat{flex:1;min-width:140px;text-align:center;padding:18px 10px;border-radius:20px;
background:linear-gradient(160deg,rgba(255,255,255,.16),rgba(255,255,255,.05));
border:1px solid rgba(255,255,255,.22);backdrop-filter:blur(14px);
box-shadow:0 12px 30px rgba(2,8,35,.35),inset 0 1px 0 rgba(255,255,255,.3);color:#c7d7f5;font-size:14px}
.stat b{font-size:26px;display:block;margin-top:6px;color:#fff}
details{margin-top:12px}summary{cursor:pointer;color:#7dd3fc;padding:6px 0}
.badge{display:inline-block;padding:3px 12px;border-radius:999px;font-size:13px;border:1px solid rgba(255,255,255,.3);
background:rgba(255,255,255,.12);vertical-align:middle}
`

const loginPage = `<!doctype html><html lang="zh"><head><meta charset="utf-8"><title>Phone Server 电脑版登录</title>
<style>` + glassCSS + `
body{display:flex;align-items:center;justify-content:center}
.login{width:360px;max-width:92vw;text-align:center;padding:36px 30px}
.login input{width:100%;text-align:center}
.login button{width:100%;margin-top:10px}
.logo{font-size:52px;margin-bottom:6px;filter:drop-shadow(0 10px 24px rgba(56,189,248,.6))}
</style></head>
<body><div class="card login"><div class="logo">🌐</div><div class="big">Phone Server</div>
<p class="muted">电脑版 · 请输入管理密码</p><input id="p" type="password" placeholder="管理密码">
<button onclick="go()">登录</button></div>
<script>async function go(){let fd=new FormData();fd.append('password',p.value);let r=await fetch('/api/login',{method:'POST',body:fd});if(r.ok)location.reload();else alert(await r.text())}
p.addEventListener('keydown',e=>{if(e.key=='Enter')go()})</script></body></html>`

const page = `<!doctype html><html lang="zh"><head><meta charset="utf-8"><title>Phone Server 电脑版</title>
<style>` + glassCSS + `</style></head><body><div class="wrap">
<div class="card"><div class="big"><span style="-webkit-text-fill-color:initial">🌐</span> Phone Server 电脑版 <span id="ver" style="-webkit-text-fill-color:#7dd3fc;font-size:20px"></span></div>
<p class="muted">上传源码 zip 就能开网站，同一 WiFi 可打开，也可开外网通道和固定域名。</p>
<div class="row">
<div class="stat">网站<b id="stSites">-</b></div>
<div class="stat">运行中<b id="stRun">-</b></div>
<div class="stat">总访问<b id="stVisits">-</b></div>
<div class="stat">数据大小<b id="stData">-</b></div>
<div class="stat">已运行<b id="stUp">-</b></div>
</div>
<p id="env" class="muted"></p></div>

<div class="card tabs">
<button class="on" onclick="tab('sites',this)">🌐 网站</button>
<button onclick="tab('pay',this)">💳 收款</button>
<button onclick="tab('db',this)">🗄 数据库</button>
<button onclick="tab('move',this)">📦 备份搬家</button>
<button onclick="tab('mon',this)">📈 监控</button>
<button onclick="tab('set',this)">⚙️ 设置</button>
</div>

<div id="tab-sites">
<div class="card"><h3>📤 上传源码 zip 部署新网站</h3>
<input type="file" id="zip" accept=".zip"><input id="zipName" placeholder="网站名字（可空）">
<button onclick="up()">上传部署</button>
<p class="muted">同名网站会覆盖源码（数据文件在源码包里的一并覆盖，覆盖前先备份）。PHP 网站需电脑有 PHP 或程序旁放 php 文件夹。</p></div>
<div id="siteList"></div>
</div>

<div id="tab-pay" style="display:none"><div class="card"><h3>💳 收款码</h3>
<p>微信收款码 <input type="file" id="wx" accept="image/*"><button onclick="qr('wechat',wx)">保存</button> <span id="wxs"></span></p>
<p>支付宝收款码 <input type="file" id="ali" accept="image/*"><button onclick="qr('alipay',ali)">保存</button> <span id="alis"></span></p>
<p class="muted">顾客打开 网站网址/__pay/wechat 或 /__pay/alipay 看到收款码。电脑收不到微信到账通知，自动确认发卡请用手机版；电脑版适合展示收款码+手动确认。</p></div></div>

<div id="tab-db" style="display:none"><div class="card"><h3>🗄 数据库</h3>
<p id="dbState"></p>
<button class="green" onclick="act('/api/mysql?action=start')">启动 MySQL/MariaDB</button>
<button class="gray" onclick="act('/api/mysql?action=stop')">停止数据库</button>
<p class="muted">SQLite 数据库不用安装，随网站文件走（每个网站卡片里列出 .db 文件）。MySQL/MariaDB：把 mariadb 文件夹放到程序旁边（mariadb/bin/mariadbd.exe）或安装 MariaDB，连接 127.0.0.1:3306。</p></div></div>

<div id="tab-move" style="display:none"><div class="card"><h3>📦 备份 / 换电脑搬家</h3>
<p>导出全部（网站+设置+收款码）：<input id="movePass" type="password" placeholder="搬家密码（可空，设了整包加密）">
<button onclick="exportAll()">导出搬家包</button></p>
<p>导入搬家包：<input type="file" id="pack"><input id="impPass" type="password" placeholder="搬家密码（加密包才填）">
<button onclick="importAll()">导入恢复</button></p>
<p class="muted">单个网站备份在网站卡片里点「整站备份」下载 zip，恢复时用上传部署选那个 zip 即可。搬家包含全部数据和令牌，像保管密码一样保管。</p></div></div>

<div id="tab-mon" style="display:none"><div class="card"><h3>📈 监控记录</h3>
<p id="monState" class="muted"></p><pre id="logBox">加载中…</pre>
<button class="gray" onclick="loadLogs()">刷新记录</button></div></div>

<div id="tab-set" style="display:none"><div class="card"><h3>⚙️ 设置</h3>
<p>管理密码（打开管理界面要登录，留空保存=取消）：<input id="adminPass" type="password" placeholder="新管理密码">
<button onclick="saveAdmin()">保存</button> <span id="adminState"></span></p>
<p class="muted">数据在程序旁 PhoneServerData 文件夹，拷走整个文件夹也能搬家。管理界面只在本机 127.0.0.1 打开，别人连不上。</p></div></div>
</div>
<script>
let S=null;
function tab(id,btn){for(let t of['sites','pay','db','move','mon','set'])document.getElementById('tab-'+t).style.display=t==id?'':'none';
for(let b of document.querySelectorAll('.tabs button'))b.classList.remove('on');btn.classList.add('on');if(id=='mon')loadLogs()}
function esc(s){return String(s??'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
async function load(){S=await(await fetch('/api/state')).json();
ver.textContent=S.version;
stSites.textContent=S.sites.length;stRun.textContent=S.sites.filter(x=>x.running).length;
stVisits.textContent=S.sites.reduce((a,x)=>a+x.visits,0);stData.textContent=S.dataSize;stUp.textContent=S.uptimeMin+' 分钟';
env.innerHTML='本机局域网 IP：'+S.lanIP+'　PHP：'+(S.php?'<span class="ok">'+esc(S.phpVersion)+'</span>':'<span class="bad">没检测到（静态站可跑，PHP 站请放 php 文件夹到程序旁）</span>')
+'　SSH 通道：'+(S.ssh?'<span class="ok">可用</span>':'<span class="bad">没检测到 OpenSSH 客户端</span>');
wxs.textContent=S.wechatQR?'✅ 已保存':'';alis.textContent=S.alipayQR?'✅ 已保存':'';
dbState.innerHTML='MySQL/MariaDB：'+(S.mysql?(S.mysqlRunning?'<span class="ok">运行中 127.0.0.1:3306</span>':'已检测到，未启动'):'<span class="bad">没检测到</span>');
adminState.textContent=S.hasAdmin?'当前已设管理密码':'当前没设管理密码';
monState.textContent='程序内存约 '+S.memMB+' MB，已运行 '+S.uptimeMin+' 分钟，数据 '+S.dataSize;
siteList.innerHTML=S.sites.length?S.sites.map(siteCard).join(''):'<div class="card muted">还没网站，先在上面上传源码 zip。</div>';
}
function siteCard(x){let n=esc(x.name);
return '<div class="card"><h3>'+n+' '+(x.running?'<span class="badge ok">● 运行中</span>':'<span class="badge bad">○ 未启动</span>')
+' <span class="muted">'+(x.isPHP?'PHP 网站':'静态网站')+' · '+x.size+' · 访问 '+x.visits+' 次'+(x.running?' · 已运行 '+x.uptimeMin+' 分钟':'')+'</span></h3>'
+'<p>本机网址：<a target="_blank" href="'+x.local+'">'+x.local+'</a><br>局域网网址（同一 WiFi）：<a target="_blank" href="'+x.lan+'">'+x.lan+'</a>'
+(x.domain?'<br>固定域名：http://'+esc(x.domain)+':'+x.port:'')
+(x.tunnelURL?'<br>外网网址：<a target="_blank" href="'+x.tunnelURL+'">'+x.tunnelURL+'</a>':x.tunnelOn?'<br>外网通道启动中，稍等刷新…':'')
+'</p>'
+'<button class="green" onclick="act(\'/api/start?site='+encodeURIComponent(x.name)+'\')">▶ 启动</button>'
+'<button class="gray" onclick="act(\'/api/stop?site='+encodeURIComponent(x.name)+'\')">停止</button>'
+'<button onclick="tunnel(\''+n+'\',\'on\',\'localhost.run\')">开外网通道</button>'
+'<button class="gray" onclick="tunnel(\''+n+'\',\'on\',\'pinggy\')">备用通道</button>'
+'<button class="gray" onclick="tunnel(\''+n+'\',\'off\',\'\')">关通道</button>'
+'<button class="gray" onclick="location.href=\'/api/backup-site?site='+encodeURIComponent(x.name)+'\'">整站备份</button>'
+'<button class="red" onclick="delSite(\''+n+'\')">删除网站</button>'
+(x.sqlite.length?'<p class="muted">SQLite 数据库：'+x.sqlite.map(d=>esc(d.file)+'（'+d.size+'）').join('、')+'</p>':'')
+'<details><summary>网站设置（端口 / 固定域名 / 访问密码 / 开机自启）</summary>'
+'<p>端口 <input id="port-'+n+'" type="number" value="'+x.port+'" style="width:90px">'
+' 固定域名 <input id="domain-'+n+'" value="'+esc(x.domain)+'" placeholder="如 shop.example.com">'
+' Cloudflare 令牌 <input id="cf-'+n+'" type="password" placeholder="'+(x.hasCFToken?'已保存，留空不改':'填令牌才能同步域名')+'"></p>'
+'<p>访问密码 <input id="ap-'+n+'" type="password" placeholder="'+(x.hasAccessPass?'已设，重新填才改，清空保存取消':'可空，设了顾客要输密码')+'">'
+' <label><input id="auto-'+n+'" type="checkbox" '+(x.autoStart?'checked':'')+'> 程序启动时自动开这个网站</label></p>'
+'<button onclick="saveSite(\''+n+'\')">保存设置</button>'
+'<button class="gray" onclick="act(\'/api/domain-sync?site='+encodeURIComponent(x.name)+'\')">同步固定域名到本机</button>'
+'<p class="muted">固定域名需托管在 Cloudflare，令牌要有 DNS 编辑权限；同步后还需路由器端口映射。免费外网通道网址每次会变，固定域名不变。</p>'
+'</details></div>'}
async function act(u){alert(await(await fetch(u)).text());load()}
async function up(){if(!zip.files[0])return alert('先选源码 zip');let fd=new FormData();fd.append('zip',zip.files[0]);fd.append('name',zipName.value);alert(await(await fetch('/api/upload',{method:'POST',body:fd})).text());load()}
async function qr(k,el){if(!el.files[0])return alert('先选收款码图片');let fd=new FormData();fd.append('img',el.files[0]);alert(await(await fetch('/api/payqr?kind='+k,{method:'POST',body:fd})).text());load()}
async function tunnel(n,a,ch){alert(await(await fetch('/api/tunnel?site='+encodeURIComponent(n)+'&action='+a+'&channel='+ch)).text());setTimeout(load,3000);load()}
async function delSite(n){if(confirm('删除网站 '+n+'？源码和数据一起删，先备份。'))act('/api/delete?site='+encodeURIComponent(n))}
async function saveSite(n){let fd=new FormData();fd.append('site',n);
fd.append('port',document.getElementById('port-'+n).value);
fd.append('domain',document.getElementById('domain-'+n).value);
fd.append('cfToken',document.getElementById('cf-'+n).value);
fd.append('accessPass',document.getElementById('ap-'+n).value);
fd.append('autoStart',document.getElementById('auto-'+n).checked?'1':'0');
alert(await(await fetch('/api/site-settings',{method:'POST',body:fd})).text());load()}
async function exportAll(){let fd=new FormData();fd.append('password',movePass.value);
let r=await fetch('/api/export-all',{method:'POST',body:fd});let b=await r.blob();
let a=document.createElement('a');a.href=URL.createObjectURL(b);
a.download=movePass.value?'phoneserver-move.psmove':'phoneserver-move.zip';a.click()}
async function importAll(){if(!pack.files[0])return alert('先选搬家包');let fd=new FormData();fd.append('pack',pack.files[0]);fd.append('password',impPass.value);
alert(await(await fetch('/api/import-all',{method:'POST',body:fd})).text());load()}
async function saveAdmin(){let fd=new FormData();fd.append('adminPassword',adminPass.value);
alert(await(await fetch('/api/settings',{method:'POST',body:fd})).text());load()}
async function loadLogs(){let l=await(await fetch('/api/logs')).json();logBox.textContent=l.join('\n')||'暂无记录'}
load();setInterval(load,15000);
</script></body></html>`
