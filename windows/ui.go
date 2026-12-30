package main

const loginPage = `<!doctype html><html lang="zh"><head><meta charset="utf-8"><title>Phone Server 电脑版登录</title>
<style>body{font-family:"Microsoft YaHei",sans-serif;background:#0b1226;color:#eef;display:flex;justify-content:center;padding-top:120px}.card{background:#16204a;border-radius:16px;padding:28px;width:320px;text-align:center}input{width:90%;padding:12px;border-radius:10px;border:0;margin:12px 0}button{background:#1677ff;color:#fff;border:0;border-radius:10px;padding:12px 30px;font-size:16px;cursor:pointer}</style></head>
<body><div class="card"><h2>Phone Server 电脑版</h2><p>请输入管理密码</p><input id="p" type="password" placeholder="管理密码"><br><button onclick="go()">登录</button></div>
<script>async function go(){let fd=new FormData();fd.append('password',p.value);let r=await fetch('/api/login',{method:'POST',body:fd});if(r.ok)location.reload();else alert(await r.text())}</script></body></html>`

const page = `<!doctype html><html lang="zh"><head><meta charset="utf-8"><title>Phone Server 电脑版</title>
<style>
body{font-family:"Microsoft YaHei",sans-serif;background:#0b1226;color:#eef;margin:0;padding:20px}
.wrap{max-width:900px;margin:auto}
.card{background:#16204a;border:1px solid #2a3a7a;border-radius:16px;padding:20px;margin:14px 0}
button{background:#1677ff;color:#fff;border:0;border-radius:10px;padding:10px 18px;font-size:15px;cursor:pointer;margin:4px}
button.gray{background:#33406e}button.red{background:#c0392b}button.green{background:#1a9e5c}
input,select{padding:9px;border-radius:8px;border:1px solid #445;margin:4px;background:#0e1738;color:#eef}
a{color:#7cc4ff}.big{font-size:28px;font-weight:bold}.ok{color:#2ecc71}.bad{color:#ff7675}.muted{color:#9fb0d8;font-size:14px}
.tabs button{background:#1c2a5e}.tabs button.on{background:#1677ff}
pre{background:#0e1738;border-radius:10px;padding:12px;max-height:300px;overflow:auto;font-size:13px;white-space:pre-wrap}
.row{display:flex;flex-wrap:wrap;gap:14px}.stat{flex:1;min-width:130px;background:#0e1738;border-radius:12px;padding:14px;text-align:center}
.stat b{font-size:22px;display:block}
details{margin-top:10px}summary{cursor:pointer;color:#7cc4ff}
</style></head><body><div class="wrap">
<div class="card"><div class="big">Phone Server 电脑版 <span id="ver"></span></div>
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
<button class="on" onclick="tab('sites',this)">网站</button>
<button onclick="tab('pay',this)">收款</button>
<button onclick="tab('db',this)">数据库</button>
<button onclick="tab('move',this)">备份搬家</button>
<button onclick="tab('mon',this)">监控</button>
<button onclick="tab('set',this)">设置</button>
</div>

<div id="tab-sites">
<div class="card"><h3>上传源码 zip 部署新网站</h3>
<input type="file" id="zip" accept=".zip"><input id="zipName" placeholder="网站名字（可空）">
<button onclick="up()">上传部署</button>
<p class="muted">同名网站会覆盖源码（数据文件在源码包里的一并覆盖，覆盖前先备份）。PHP 网站需电脑有 PHP 或程序旁放 php 文件夹。</p></div>
<div id="siteList"></div>
</div>

<div id="tab-pay" style="display:none"><div class="card"><h3>收款码</h3>
<p>微信收款码 <input type="file" id="wx" accept="image/*"><button onclick="qr('wechat',wx)">保存</button> <span id="wxs"></span></p>
<p>支付宝收款码 <input type="file" id="ali" accept="image/*"><button onclick="qr('alipay',ali)">保存</button> <span id="alis"></span></p>
<p class="muted">顾客打开 网站网址/__pay/wechat 或 /__pay/alipay 看到收款码。电脑收不到微信到账通知，自动确认发卡请用手机版；电脑版适合展示收款码+手动确认。</p></div></div>

<div id="tab-db" style="display:none"><div class="card"><h3>数据库</h3>
<p id="dbState"></p>
<button class="green" onclick="act('/api/mysql?action=start')">启动 MySQL/MariaDB</button>
<button class="gray" onclick="act('/api/mysql?action=stop')">停止数据库</button>
<p class="muted">SQLite 数据库不用安装，随网站文件走（每个网站卡片里列出 .db 文件）。MySQL/MariaDB：把 mariadb 文件夹放到程序旁边（mariadb/bin/mariadbd.exe）或安装 MariaDB，连接 127.0.0.1:3306。</p></div></div>

<div id="tab-move" style="display:none"><div class="card"><h3>备份 / 换电脑搬家</h3>
<p>导出全部（网站+设置+收款码）：<input id="movePass" type="password" placeholder="搬家密码（可空，设了整包加密）">
<button onclick="exportAll()">导出搬家包</button></p>
<p>导入搬家包：<input type="file" id="pack"><input id="impPass" type="password" placeholder="搬家密码（加密包才填）">
<button onclick="importAll()">导入恢复</button></p>
<p class="muted">单个网站备份在网站卡片里点「整站备份」下载 zip，恢复时用上传部署选那个 zip 即可。搬家包含全部数据和令牌，像保管密码一样保管。</p></div></div>

<div id="tab-mon" style="display:none"><div class="card"><h3>监控记录</h3>
<p id="monState" class="muted"></p><pre id="logBox">加载中…</pre>
<button class="gray" onclick="loadLogs()">刷新记录</button></div></div>

<div id="tab-set" style="display:none"><div class="card"><h3>设置</h3>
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
wxs.textContent=S.wechatQR?'已保存':'';alis.textContent=S.alipayQR?'已保存':'';
dbState.innerHTML='MySQL/MariaDB：'+(S.mysql?(S.mysqlRunning?'<span class="ok">运行中 127.0.0.1:3306</span>':'已检测到，未启动'):'<span class="bad">没检测到</span>');
adminState.textContent=S.hasAdmin?'当前已设管理密码':'当前没设管理密码';
monState.textContent='程序内存约 '+S.memMB+' MB，已运行 '+S.uptimeMin+' 分钟，数据 '+S.dataSize;
siteList.innerHTML=S.sites.length?S.sites.map(siteCard).join(''):'<div class="card">还没网站，先在上面上传源码 zip。</div>';
}
function siteCard(x){let n=esc(x.name);
return '<div class="card"><h3>'+n+' '+(x.running?'<span class="ok">● 运行中</span>':'<span class="bad">○ 未启动</span>')
+' <span class="muted">'+(x.isPHP?'PHP 网站':'静态网站')+' · '+x.size+' · 访问 '+x.visits+' 次'+(x.running?' · 已运行 '+x.uptimeMin+' 分钟':'')+'</span></h3>'
+'<p>本机网址：<a target="_blank" href="'+x.local+'">'+x.local+'</a><br>局域网网址（同一 WiFi）：<a target="_blank" href="'+x.lan+'">'+x.lan+'</a>'
+(x.domain?'<br>固定域名：http://'+esc(x.domain)+':'+x.port:'')
+(x.tunnelURL?'<br>外网网址：<a target="_blank" href="'+x.tunnelURL+'">'+x.tunnelURL+'</a>':x.tunnelOn?'<br>外网通道启动中，稍等刷新…':'')
+'</p>'
+'<button class="green" onclick="act(\'/api/start?site='+encodeURIComponent(x.name)+'\')">启动</button>'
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
