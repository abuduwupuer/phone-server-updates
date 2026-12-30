package main

// 玻璃拟态界面 + 流动光晕背景（动画/颜色/深浅可设置，默认清新浅色不太蓝）
const glassCSS = `
*{box-sizing:border-box}
/* 流动光晕背景（像 DeepSeek 那种慢慢漂移的光团），颜色/深浅/动画可在设置里改，默认清新浅色不太蓝 */
html[data-mode=light]{--bgbase:linear-gradient(160deg,#f8faf8,#edf3f0 50%,#f5f1e9);--text:#21303c;--muted:#5d6f7d;
--card:rgba(255,255,255,.52);--card2:rgba(255,255,255,.34);--border:rgba(255,255,255,.85);--input:rgba(255,255,255,.68);
--pre:rgba(255,255,255,.55);--shadow:0 18px 45px rgba(70,95,95,.16);--orbop:.8;--veil:rgba(255,255,255,.28);
--ok:#15803d;--bad:#e11d48;--link:#1d6fb8;--ph:#8aa0b0}
html[data-mode=dark]{--bgbase:linear-gradient(160deg,#10151c,#151a21 50%,#1a1722);--text:#eef2f5;--muted:#a7b3bf;
--card:rgba(255,255,255,.09);--card2:rgba(255,255,255,.05);--border:rgba(255,255,255,.18);--input:rgba(0,0,0,.28);
--pre:rgba(0,0,0,.32);--shadow:0 18px 45px rgba(0,0,0,.45);--orbop:.5;--veil:rgba(0,0,0,.16);
--ok:#4ade80;--bad:#fda4af;--link:#7dd3fc;--ph:#7d8b99}
html[data-color=fresh]{--c1:#8fe3cf;--c2:#a9c7f5;--c3:#ddefb4;--a1:#14b8a6;--a2:#3b82c4}
html[data-color=bluepurple]{--c1:#93c5fd;--c2:#c4b5fd;--c3:#67e8f9;--a1:#3b82f6;--a2:#8b5cf6}
html[data-color=warm]{--c1:#fcd9a8;--c2:#f9a8b8;--c3:#fde68a;--a1:#f59e0b;--a2:#ec4899}
html[data-color=mint]{--c1:#a7f3d0;--c2:#6ee7c8;--c3:#d9f99d;--a1:#10b981;--a2:#14b8a6}
html[data-color=rose]{--c1:#fbcfe8;--c2:#ddd6fe;--c3:#fda4af;--a1:#ec4899;--a2:#8b5cf6}
body{font-family:"Microsoft YaHei","PingFang SC",sans-serif;color:var(--text);margin:0;padding:28px 20px 40px;min-height:100vh}
.bg{position:fixed;inset:0;overflow:hidden;z-index:-1;background:var(--bgbase)}
.orb{position:absolute;border-radius:50%;filter:blur(70px);opacity:var(--orbop);will-change:transform}
.o1{width:56vw;height:56vw;left:-14vw;top:-24vw;background:radial-gradient(circle at 35% 35%,var(--c1),transparent 68%);animation:drift1 calc(24s/var(--speed,1)) ease-in-out infinite alternate}
.o2{width:48vw;height:48vw;right:-12vw;top:-16vw;background:radial-gradient(circle at 60% 40%,var(--c2),transparent 68%);animation:drift2 calc(30s/var(--speed,1)) ease-in-out infinite alternate}
.o3{width:52vw;height:52vw;left:24vw;bottom:-30vw;background:radial-gradient(circle at 50% 50%,var(--c3),transparent 68%);animation:drift3 calc(36s/var(--speed,1)) ease-in-out infinite alternate}
.o4{width:26vw;height:26vw;right:16vw;bottom:6vh;background:radial-gradient(circle at 50% 50%,var(--c1),transparent 68%);animation:drift2 calc(20s/var(--speed,1)) ease-in-out infinite alternate-reverse}
@keyframes drift1{from{transform:translate(0,0) scale(1)}to{transform:translate(9vw,7vh) scale(1.18)}}
@keyframes drift2{from{transform:translate(0,0) scale(1.1)}to{transform:translate(-8vw,10vh) scale(.92)}}
@keyframes drift3{from{transform:translate(0,0) scale(.95)}to{transform:translate(7vw,-9vh) scale(1.2)}}
.bgveil{position:absolute;inset:0;background:linear-gradient(180deg,transparent,var(--veil))}
html.no-anim .orb{animation:none}
@media (prefers-reduced-motion:reduce){.orb{animation:none}}
.wrap{max-width:960px;margin:auto}
.card{background:linear-gradient(145deg,var(--card),var(--card2));
border:1px solid var(--border);border-radius:24px;padding:24px;margin:16px 0;
backdrop-filter:blur(18px) saturate(150%);-webkit-backdrop-filter:blur(18px) saturate(150%);
box-shadow:var(--shadow),inset 0 1px 0 rgba(255,255,255,.35)}
.card h3{margin:0 0 14px;font-size:19px;letter-spacing:.5px}
button{background:linear-gradient(135deg,var(--a1),var(--a2));color:#fff;border:1px solid rgba(255,255,255,.4);
border-radius:14px;padding:11px 20px;font-size:15px;cursor:pointer;margin:4px;
box-shadow:0 8px 22px rgba(60,90,110,.28),inset 0 1px 0 rgba(255,255,255,.4);transition:.18s}
button:hover{transform:translateY(-1px)}
button.gray{background:linear-gradient(145deg,var(--card),var(--card2));color:var(--text);box-shadow:0 6px 18px rgba(60,90,110,.16),inset 0 1px 0 rgba(255,255,255,.35)}
button.red{background:linear-gradient(135deg,#fb7185,#e11d48)}
button.green{background:linear-gradient(135deg,#34d399,#059669)}
input,select{padding:11px 14px;border-radius:14px;border:1px solid var(--border);margin:4px;
background:var(--input);color:var(--text);backdrop-filter:blur(10px);outline:none;font-size:15px}
input:focus,select:focus{border-color:var(--a1);box-shadow:0 0 0 3px rgba(20,184,166,.25)}
input::placeholder{color:var(--ph)}
input[type=file]{padding:9px 12px}
input[type=checkbox]{width:18px;height:18px;vertical-align:-3px;accent-color:var(--a1)}
a{color:var(--link);text-decoration:none}a:hover{text-decoration:underline}
.big{font-size:32px;font-weight:800;letter-spacing:1px;background:linear-gradient(90deg,var(--text),var(--a2));
-webkit-background-clip:text;background-clip:text;-webkit-text-fill-color:transparent}
.ok{color:var(--ok)}.bad{color:var(--bad)}.muted{color:var(--muted);font-size:14px;line-height:1.7}
.tabs{display:flex;flex-wrap:wrap;gap:8px;padding:14px}
.tabs button{flex:1;min-width:110px;background:linear-gradient(145deg,var(--card),var(--card2));color:var(--text);
box-shadow:inset 0 1px 0 rgba(255,255,255,.35);border-radius:16px;padding:13px 10px}
.tabs button.on{background:linear-gradient(135deg,var(--a1),var(--a2));color:#fff;
box-shadow:0 10px 26px rgba(60,90,110,.32),inset 0 1px 0 rgba(255,255,255,.45)}
pre{background:var(--pre);border:1px solid var(--border);border-radius:16px;padding:16px;
max-height:320px;overflow:auto;font-size:13px;white-space:pre-wrap;line-height:1.7;color:var(--text)}
.row{display:flex;flex-wrap:wrap;gap:14px}
.stat{flex:1;min-width:140px;text-align:center;padding:18px 10px;border-radius:20px;
background:linear-gradient(160deg,var(--card),var(--card2));
border:1px solid var(--border);backdrop-filter:blur(14px);
box-shadow:var(--shadow),inset 0 1px 0 rgba(255,255,255,.35);color:var(--muted);font-size:14px}
.stat b{font-size:26px;display:block;margin-top:6px;color:var(--text)}
details{margin-top:12px}summary{cursor:pointer;color:var(--link);padding:6px 0}
.badge{display:inline-block;padding:3px 12px;border-radius:999px;font-size:13px;border:1px solid var(--border);
background:var(--card2);vertical-align:middle}
.setrow{display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin:10px 0}
.setrow label{min-width:96px;font-weight:600}
`

// 流动背景层 + 打开页面前先套上用户保存的背景设置（动画/颜色/深浅，存在浏览器里）
const bgHTML = `<div class="bg" aria-hidden="true"><div class="orb o1"></div><div class="orb o2"></div><div class="orb o3"></div><div class="orb o4"></div><div class="bgveil"></div></div>`
const bgInitJS = `<script>(function(){try{var b=JSON.parse(localStorage.getItem('ps-bg')||'{}');
var m=b.mode||'light';if(m=='auto')m=matchMedia('(prefers-color-scheme: dark)').matches?'dark':'light';
document.documentElement.dataset.mode=m;document.documentElement.dataset.color=b.color||'fresh';
document.documentElement.style.setProperty('--speed',b.speed||1);
if(b.anim===false)document.documentElement.classList.add('no-anim')}catch(e){}})()</script>`

const loginPage = `<!doctype html><html lang="zh"><head><meta charset="utf-8"><title>Phone Server 电脑版登录</title>
<style>` + glassCSS + `
body{display:flex;align-items:center;justify-content:center}
.login{width:360px;max-width:92vw;text-align:center;padding:36px 30px}
.login input{width:100%;text-align:center}
.login button{width:100%;margin-top:10px}
.logo{font-size:52px;margin-bottom:6px;filter:drop-shadow(0 10px 24px rgba(20,184,166,.45))}
</style>` + bgInitJS + `</head>
<body>` + bgHTML + `<div class="card login"><div class="logo">🌐</div><div class="big">Phone Server</div>
<p class="muted">电脑版 · 请输入管理密码</p><input id="p" type="password" placeholder="管理密码">
<button onclick="go()">登录</button></div>
<script>async function go(){let fd=new FormData();fd.append('password',p.value);let r=await fetch('/api/login',{method:'POST',body:fd});if(r.ok)location.reload();else alert(await r.text())}
p.addEventListener('keydown',e=>{if(e.key=='Enter')go()})</script></body></html>`

const page = `<!doctype html><html lang="zh"><head><meta charset="utf-8"><title>Phone Server 电脑版</title>
<style>` + glassCSS + `</style>` + bgInitJS + `</head><body>` + bgHTML + `<div class="wrap">
<div class="card"><div class="big"><span style="-webkit-text-fill-color:initial">🌐</span> Phone Server 电脑版 <span id="ver" style="-webkit-text-fill-color:var(--a1);font-size:20px"></span></div>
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

<div id="tab-set" style="display:none"><div class="card"><h3>🎨 外观背景</h3>
<div class="setrow"><label>深浅</label><select id="bgMode" onchange="saveBg()">
<option value="light">浅色</option><option value="dark">深色</option><option value="auto">跟随系统</option></select></div>
<div class="setrow"><label>颜色主题</label><select id="bgColor" onchange="saveBg()">
<option value="fresh">清新青绿（默认，不太蓝）</option><option value="bluepurple">蓝紫</option>
<option value="warm">暖阳橙粉</option><option value="mint">薄荷绿</option><option value="rose">粉霞紫</option></select></div>
<div class="setrow"><label>流动动画</label><label style="min-width:0;font-weight:400"><input type="checkbox" id="bgAnim" onchange="saveBg()"> 打开（背景光晕慢慢漂移）</label></div>
<div class="setrow"><label>动画速度</label><select id="bgSpeed" onchange="saveBg()">
<option value="0.5">慢</option><option value="1">正常</option><option value="2">快</option></select></div>
<p class="muted">改完立即生效，保存在这台电脑的浏览器里，下次打开还是这个样子。关掉动画背景就静止，省电也更安静。</p></div>
<div class="card"><h3>⚙️ 设置</h3>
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
function loadBg(){let b={};try{b=JSON.parse(localStorage.getItem('ps-bg')||'{}')}catch(e){}
bgMode.value=b.mode||'light';bgColor.value=b.color||'fresh';bgAnim.checked=b.anim!==false;bgSpeed.value=String(b.speed||1)}
function saveBg(){let b={mode:bgMode.value,color:bgColor.value,anim:bgAnim.checked,speed:parseFloat(bgSpeed.value)};
try{localStorage.setItem('ps-bg',JSON.stringify(b))}catch(e){}
let m=b.mode;if(m=='auto')m=matchMedia('(prefers-color-scheme: dark)').matches?'dark':'light';
document.documentElement.dataset.mode=m;document.documentElement.dataset.color=b.color;
document.documentElement.style.setProperty('--speed',b.speed);
document.documentElement.classList.toggle('no-anim',!b.anim)}
loadBg();load();setInterval(load,15000);
</script></body></html>`
