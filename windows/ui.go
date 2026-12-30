package main

// 玻璃拟态界面 + 流动光晕背景（用户最喜欢的风格；动画/颜色/深浅可设置，默认清新浅色不太蓝）。
// 只去掉功能旁边的表情符号，不去掉玻璃和流动背景。语言切换：中文 / English / 日本語。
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
select{color:var(--text);-webkit-text-fill-color:var(--text)}
select option{color:#21303c;background:#fff;-webkit-text-fill-color:#21303c}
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
.head{display:flex;flex-wrap:wrap;align-items:baseline;gap:10px}
.ver{font-size:18px;font-weight:700;color:var(--a1);-webkit-text-fill-color:var(--a1)}
`

// 打开页面前先套上保存的深浅模式和语言，避免闪一下
const bgHTML = `<div class="bg" aria-hidden="true"><div class="orb o1"></div><div class="orb o2"></div><div class="orb o3"></div><div class="orb o4"></div><div class="bgveil"></div></div>`
const initJS = `<script>(function(){try{var b=JSON.parse(localStorage.getItem('ps-bg')||'{}');
var m=b.mode||'light';if(m=='auto')m=matchMedia('(prefers-color-scheme: dark)').matches?'dark':'light';
document.documentElement.dataset.mode=m;document.documentElement.dataset.color=b.color||'fresh';
document.documentElement.style.setProperty('--speed',b.speed||1);
if(b.anim===false)document.documentElement.classList.add('no-anim');
var l=localStorage.getItem('ps-lang')||((navigator.language||'zh').indexOf('zh')==0?'zh':(navigator.language||'').indexOf('ja')==0?'ja':'en');
document.documentElement.lang=l=='zh'?'zh-CN':l}catch(e){document.documentElement.dataset.mode='light';document.documentElement.dataset.color='fresh'}})()</script>`

// 三语字典与切换逻辑（登录页和主界面共用）
const i18nJS = `<script>
var I18N={
zh:{title:'Phone Server 电脑版',loginTitle:'Phone Server 电脑版登录',loginSub:'请输入管理密码',adminPass:'管理密码',login:'登录',
tagline:'上传源码 zip 就能开网站，同一 WiFi 可打开，也可开外网通道和固定域名。',
sites:'网站',running:'运行中',visits:'总访问',dataSize:'数据大小',uptime:'已运行',minutes:'分钟',
tabSites:'网站',tabPay:'收款',tabDb:'数据库',tabMove:'备份搬家',tabMon:'监控',tabSet:'设置',
uploadTitle:'上传源码 zip 部署新网站',siteNamePh:'网站名字（可空）',uploadBtn:'上传部署',
uploadNote:'同名网站会覆盖源码（数据文件在源码包里的一并覆盖，覆盖前先备份）。PHP 网站需电脑有 PHP 或程序旁放 php 文件夹。',
noSites:'还没网站，先在上面上传源码 zip。',
payTitle:'收款码',wxQR:'微信收款码',aliQR:'支付宝收款码',save:'保存',saved:'已保存',
payNote:'顾客打开 网站网址/__pay/wechat 或 /__pay/alipay 看到收款码。电脑收不到微信到账通知，自动确认发卡请用手机版；电脑版适合展示收款码加手动确认。',
dbTitle:'数据库',dbStart:'启动 MySQL/MariaDB',dbStop:'停止数据库',
dbNote:'SQLite 数据库不用安装，随网站文件走（每个网站卡片里列出 .db 文件）。MySQL/MariaDB：把 mariadb 文件夹放到程序旁边（mariadb/bin/mariadbd.exe）或安装 MariaDB，连接 127.0.0.1:3306。',
dbRunning:'运行中 127.0.0.1:3306',dbDetected:'已检测到，未启动',dbNone:'没检测到',
moveTitle:'备份 / 换电脑搬家',exportLabel:'导出全部（网站+设置+收款码）：',movePassPh:'搬家密码（可空，设了整包加密）',
exportBtn:'导出搬家包',importLabel:'导入搬家包：',impPassPh:'搬家密码（加密包才填）',importBtn:'导入恢复',
moveNote:'单个网站备份在网站卡片里点「整站备份」下载 zip，恢复时用上传部署选那个 zip 即可。搬家包含全部数据和令牌，像保管密码一样保管。',
monTitle:'监控记录',refresh:'刷新记录',loading:'加载中…',noLogs:'暂无记录',
langTitle:'语言 / Language',langLabel:'界面语言',langNote:'切换后立即生效，并记住，下次打开还是这个语言。',
appearance:'外观背景',modeLabel:'深浅',modeLight:'浅色',modeDark:'深色',modeAuto:'跟随系统',
appearanceNote:'改完立即生效，保存在这台电脑的浏览器里，下次打开还是这个样子。关掉动画背景就静止，省电也更安静。',colorLabel:'颜色主题',colorFresh:'清新青绿（默认，不太蓝）',colorBluePurple:'蓝紫',colorWarm:'暖阳橙粉',colorMint:'薄荷绿',colorRose:'粉霞紫',animLabel:'流动动画',animOn:'打开（背景光晕慢慢漂移）',speedLabel:'动画速度',speedSlow:'慢',speedNormal:'正常',speedFast:'快',
settings:'设置',adminLabel:'管理密码（打开管理界面要登录，留空保存=取消）：',newAdminPh:'新管理密码',
adminSet:'当前已设管理密码',adminUnset:'当前没设管理密码',
settingsNote:'数据在程序旁 PhoneServerData 文件夹，拷走整个文件夹也能搬家。管理界面只在本机 127.0.0.1 打开，别人连不上。',
lanIP:'本机局域网 IP：',phpNone:'没检测到（静态站可跑，PHP 站请放 php 文件夹到程序旁）',
sshLabel:'SSH 通道：',sshOk:'可用',sshNone:'没检测到 OpenSSH 客户端',
memLabel:'程序内存约 ',memUnit:' MB，已运行 ',dataLabel:' 分钟，数据 ',
stRunning:'运行中',stStopped:'未启动',phpSite:'PHP 网站',staticSite:'静态网站',visitsUnit:' 次访问',ranFor:'已运行 ',
localUrl:'本机网址：',lanUrl:'局域网网址（同一 WiFi）：',domainLabel:'固定域名：',tunnelUrl:'外网网址：',tunnelStarting:'外网通道启动中，稍等刷新…',
start:'启动',stop:'停止',tunnelOn:'开外网通道（自动选最快）',tunnelBackup:'备用通道',tunnelOff:'关通道',backupSite:'整站备份',deleteSite:'删除网站',
sqliteLabel:'SQLite 数据库：',siteSettings:'网站设置（端口 / 固定域名 / 访问密码 / 开机自启）',
port:'端口',domain:'固定域名',domainPh:'如 shop.example.com',cfToken:'Cloudflare 令牌',
cfSavedPh:'已保存，留空不改',cfPh:'填令牌才能同步域名',accessPass:'访问密码',
accessSetPh:'已设，重新填才改，清空保存取消',accessPh:'可空，设了顾客要输密码',
autoStart:'程序启动时自动开这个网站',saveSettings:'保存设置',syncDomain:'同步固定域名到本机',
domainNote:'固定域名需托管在 Cloudflare，令牌要有 DNS 编辑权限；同步后还需路由器端口映射。免费外网通道网址每次会变，固定域名不变。',
pickZip:'先选源码 zip',pickQR:'先选收款码图片',pickPack:'先选搬家包',
confirmDelete:'删除网站 {n}？源码和数据一起删，先备份。'},
en:{title:'Phone Server for Windows',loginTitle:'Phone Server sign in',loginSub:'Enter the admin password',adminPass:'Admin password',login:'Sign in',
tagline:'Upload a source zip to run a website. Reachable on the same Wi-Fi, or via a public tunnel and your own domain.',
sites:'Sites',running:'Running',visits:'Total visits',dataSize:'Data size',uptime:'Uptime',minutes:'min',
tabSites:'Sites',tabPay:'Payments',tabDb:'Database',tabMove:'Backup & Move',tabMon:'Monitor',tabSet:'Settings',
uploadTitle:'Deploy a new site from a source zip',siteNamePh:'Site name (optional)',uploadBtn:'Upload & deploy',
uploadNote:'A site with the same name will be overwritten, including data files in the zip. Back up first. PHP sites need PHP on this PC or a php folder next to the program.',
noSites:'No sites yet. Upload a source zip above to get started.',
payTitle:'Payment QR codes',wxQR:'WeChat QR code',aliQR:'Alipay QR code',save:'Save',saved:'Saved',
payNote:'Customers open your-site/__pay/wechat or /__pay/alipay to see the QR code. A PC cannot receive WeChat payment notifications, so automatic confirmation needs the phone version; on PC, confirm payments manually.',
dbTitle:'Database',dbStart:'Start MySQL/MariaDB',dbStop:'Stop database',
dbNote:'SQLite needs no installation and travels with the site files (.db files are listed on each site card). For MySQL/MariaDB, put a mariadb folder next to the program (mariadb/bin/mariadbd.exe) or install MariaDB. Connect at 127.0.0.1:3306.',
dbRunning:'Running at 127.0.0.1:3306',dbDetected:'Detected, not started',dbNone:'Not detected',
moveTitle:'Backup / move to another PC',exportLabel:'Export everything (sites + settings + QR codes):',movePassPh:'Move password (optional, encrypts the package)',
exportBtn:'Export move package',importLabel:'Import a move package:',impPassPh:'Move password (only for encrypted packages)',importBtn:'Import & restore',
moveNote:'For a single site, use "Full backup" on its card to download a zip, and restore it via upload. A move package contains all data and tokens; guard it like a password.',
monTitle:'Monitor log',refresh:'Refresh',loading:'Loading…',noLogs:'No log entries yet',
langTitle:'Language / 语言',langLabel:'Interface language',langNote:'Takes effect immediately and is remembered for next time.',
appearance:'Appearance & background',modeLabel:'Theme',modeLight:'Light',modeDark:'Dark',modeAuto:'Follow system',
appearanceNote:'Takes effect immediately and is saved in this PC browser for next time. Turn animation off for a still background.',colorLabel:'Color theme',colorFresh:'Fresh teal (default)',colorBluePurple:'Blue & purple',colorWarm:'Warm orange & pink',colorMint:'Mint green',colorRose:'Pink & violet',animLabel:'Flowing animation',animOn:'On (background glow drifts slowly)',speedLabel:'Animation speed',speedSlow:'Slow',speedNormal:'Normal',speedFast:'Fast',
settings:'Settings',adminLabel:'Admin password (required to open this console; save empty to remove):',newAdminPh:'New admin password',
adminSet:'An admin password is set',adminUnset:'No admin password set',
settingsNote:'Data lives in the PhoneServerData folder next to the program; copying that folder also moves everything. This console only opens on this PC (127.0.0.1).',
lanIP:'LAN IP: ',phpNone:'not detected (static sites still work; put a php folder next to the program for PHP sites)',
sshLabel:'SSH tunnel: ',sshOk:'available',sshNone:'OpenSSH client not detected',
memLabel:'Memory about ',memUnit:' MB, uptime ',dataLabel:' min, data ',
stRunning:'Running',stStopped:'Stopped',phpSite:'PHP site',staticSite:'Static site',visitsUnit:' visits',ranFor:'up ',
localUrl:'Local URL: ',lanUrl:'LAN URL (same Wi-Fi): ',domainLabel:'Domain: ',tunnelUrl:'Public URL: ',tunnelStarting:'Public tunnel is starting, refresh in a moment…',
start:'Start',stop:'Stop',tunnelOn:'Open public tunnel (fastest)',tunnelBackup:'Backup tunnel',tunnelOff:'Close tunnel',backupSite:'Full backup',deleteSite:'Delete site',
sqliteLabel:'SQLite databases: ',siteSettings:'Site settings (port / domain / access password / auto-start)',
port:'Port',domain:'Domain',domainPh:'e.g. shop.example.com',cfToken:'Cloudflare token',
cfSavedPh:'Saved, leave empty to keep',cfPh:'Required to sync the domain',accessPass:'Access password',
accessSetPh:'Set; type to change, clear and save to remove',accessPh:'Optional; visitors must enter it',
autoStart:'Start this site when the program starts',saveSettings:'Save settings',syncDomain:'Sync domain to this PC',
domainNote:'The domain must be on Cloudflare and the token needs DNS edit permission. Router port forwarding is still required. Free tunnel URLs change each time; your domain does not.',
pickZip:'Choose a source zip first',pickQR:'Choose a QR code image first',pickPack:'Choose a move package first',
confirmDelete:'Delete site {n}? Its files and data will be removed. Back up first.'},
ja:{title:'Phone Server Windows版',loginTitle:'Phone Server ログイン',loginSub:'管理パスワードを入力してください',adminPass:'管理パスワード',login:'ログイン',
tagline:'ソース zip をアップロードするだけでサイトを開けます。同じ WiFi からも、公開トンネルや独自ドメインからもアクセスできます。',
sites:'サイト',running:'稼働中',visits:'総アクセス',dataSize:'データ量',uptime:'稼働時間',minutes:'分',
tabSites:'サイト',tabPay:'決済',tabDb:'データベース',tabMove:'バックアップ',tabMon:'監視',tabSet:'設定',
uploadTitle:'ソース zip で新しいサイトを公開',siteNamePh:'サイト名（任意）',uploadBtn:'アップロードして公開',
uploadNote:'同名サイトは上書きされます（zip 内のデータファイルも含む）。事前にバックアップしてください。PHP サイトには PC の PHP か、プログラム横の php フォルダが必要です。',
noSites:'まだサイトがありません。上のソース zip をアップロードしてください。',
payTitle:'決済 QR コード',wxQR:'WeChat QR コード',aliQR:'Alipay QR コード',save:'保存',saved:'保存済み',
payNote:'お客様は サイト/__pay/wechat または /__pay/alipay で QR コードを見られます。PC は WeChat の入金通知を受け取れないため、自動確認はスマホ版をご利用ください。PC 版では手動確認になります。',
dbTitle:'データベース',dbStart:'MySQL/MariaDB を起動',dbStop:'データベースを停止',
dbNote:'SQLite はインストール不要で、サイトファイルと一緒に移動します（.db ファイルは各サイトカードに表示）。MySQL/MariaDB は mariadb フォルダをプログラム横に置くか MariaDB をインストールしてください。接続先 127.0.0.1:3306。',
dbRunning:'稼働中 127.0.0.1:3306',dbDetected:'検出済み、未起動',dbNone:'検出されません',
moveTitle:'バックアップ / PC 移行',exportLabel:'すべて書き出す（サイト+設定+QRコード）：',movePassPh:'移行パスワード（任意、全体を暗号化）',
exportBtn:'移行パッケージを書き出す',importLabel:'移行パッケージを取り込む：',impPassPh:'移行パスワード（暗号化時のみ）',importBtn:'取り込んで復元',
moveNote:'単一サイトはカードの「全体バックアップ」で zip をダウンロードし、アップロードで復元できます。移行パッケージには全データとトークンが入るため、パスワード同様に保管してください。',
monTitle:'監視記録',refresh:'更新',loading:'読み込み中…',noLogs:'記録はまだありません',
langTitle:'言語 / Language',langLabel:'表示言語',langNote:'すぐに反映され、次回も同じ言語で開きます。',
appearance:'外観と背景',modeLabel:'テーマ',modeLight:'ライト',modeDark:'ダーク',modeAuto:'システムに合わせる',
appearanceNote:'すぐに反映され、この PC のブラウザに保存されます。アニメーションを切ると背景は静止します。',colorLabel:'カラーテーマ',colorFresh:'フレッシュな青緑（既定）',colorBluePurple:'青と紫',colorWarm:'暖かいオレンジとピンク',colorMint:'ミントグリーン',colorRose:'ピンクと紫',animLabel:'流れるアニメーション',animOn:'オン（背景の光がゆっくり漂います）',speedLabel:'アニメーション速度',speedSlow:'遅い',speedNormal:'普通',speedFast:'速い',
settings:'設定',adminLabel:'管理パスワード（管理画面を開くときに必要、空で保存すると解除）：',newAdminPh:'新しい管理パスワード',
adminSet:'管理パスワード設定済み',adminUnset:'管理パスワード未設定',
settingsNote:'データはプログラム横の PhoneServerData フォルダにあります。そのフォルダをコピーしても移行できます。管理画面はこの PC（127.0.0.1）でのみ開きます。',
lanIP:'LAN IP：',phpNone:'検出されません（静的サイトは動作します。PHP サイトは php フォルダを横に置いてください）',
sshLabel:'SSH トンネル：',sshOk:'利用可能',sshNone:'OpenSSH クライアントが検出されません',
memLabel:'メモリ約 ',memUnit:' MB、稼働 ',dataLabel:' 分、データ ',
stRunning:'稼働中',stStopped:'停止中',phpSite:'PHP サイト',staticSite:'静的サイト',visitsUnit:' 回アクセス',ranFor:'稼働 ',
localUrl:'ローカル URL：',lanUrl:'LAN URL（同じ WiFi）：',domainLabel:'ドメイン：',tunnelUrl:'公開 URL：',tunnelStarting:'公開トンネルを起動中です。少し待って更新してください…',
start:'起動',stop:'停止',tunnelOn:'公開トンネルを開く（最速を自動選択）',tunnelBackup:'予備トンネル',tunnelOff:'トンネルを閉じる',backupSite:'全体バックアップ',deleteSite:'サイトを削除',
sqliteLabel:'SQLite データベース：',siteSettings:'サイト設定（ポート / ドメイン / アクセスパスワード / 自動起動）',
port:'ポート',domain:'ドメイン',domainPh:'例 shop.example.com',cfToken:'Cloudflare トークン',
cfSavedPh:'保存済み、空なら変更なし',cfPh:'ドメイン同期に必要',accessPass:'アクセスパスワード',
accessSetPh:'設定済み、変更は入力、解除は空で保存',accessPh:'任意、訪問者に入力を求めます',
autoStart:'プログラム起動時にこのサイトを開く',saveSettings:'設定を保存',syncDomain:'ドメインをこの PC に同期',
domainNote:'ドメインは Cloudflare 管理で、トークンに DNS 編集権限が必要です。ルーターのポート転送も必要です。無料トンネルの URL は毎回変わりますが、ドメインは変わりません。',
pickZip:'先にソース zip を選んでください',pickQR:'先に QR コード画像を選んでください',pickPack:'先に移行パッケージを選んでください',
confirmDelete:'サイト {n} を削除しますか？ファイルとデータも消えます。先にバックアップしてください。'}};
var LANG=localStorage.getItem('ps-lang')||((navigator.language||'zh').indexOf('zh')==0?'zh':(navigator.language||'').indexOf('ja')==0?'ja':'en');
if(!I18N[LANG])LANG='zh';
function t(k){return (I18N[LANG]&&I18N[LANG][k])||I18N.zh[k]||k}
function applyLang(){
document.documentElement.lang=LANG=='zh'?'zh-CN':LANG;
document.querySelectorAll('[data-i18n]').forEach(function(e){e.textContent=t(e.dataset.i18n)});
document.querySelectorAll('[data-i18n-ph]').forEach(function(e){e.placeholder=t(e.dataset.i18nPh)});
var sel=document.getElementById('langSel');if(sel)sel.value=LANG;
var sel2=document.getElementById('langSelLogin');if(sel2)sel2.value=LANG;
if(typeof load=='function'&&window.S)load();
}
function setLang(l){LANG=l;try{localStorage.setItem('ps-lang',l)}catch(e){}applyLang()}
</script>`

const loginPage = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>Phone Server</title>
<style>` + glassCSS + `
body{display:flex;align-items:center;justify-content:center}
.login{width:360px;max-width:92vw;text-align:center;padding:36px 30px}
.login input{width:100%;text-align:center;margin:6px 0}
.login button{width:100%;margin:8px 0 0}
.login select{margin:0 0 14px}
</style>` + initJS + `</head>
<body>` + bgHTML + `<div class="card login">
<select id="langSelLogin" onchange="setLang(this.value)">
<option value="zh">中文</option><option value="en">English</option><option value="ja">日本語</option></select>
<div class="big">Phone Server</div>
<p class="muted" data-i18n="loginSub">请输入管理密码</p>
<input id="p" type="password" data-i18n-ph="adminPass" placeholder="管理密码">
<button onclick="go()" data-i18n="login">登录</button></div>
` + i18nJS + `
<script>document.title=t('loginTitle');applyLang();
async function go(){let fd=new FormData();fd.append('password',p.value);let r=await fetch('/api/login',{method:'POST',body:fd});if(r.ok)location.reload();else alert(await r.text())}
p.addEventListener('keydown',e=>{if(e.key=='Enter')go()})</script></body></html>`

const page = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>Phone Server</title>
<style>` + glassCSS + `</style>` + initJS + `</head><body>` + bgHTML + `<div class="wrap">
<div class="card"><div class="head"><span class="big" data-i18n="title">Phone Server 电脑版</span><span class="ver" id="ver"></span></div>
<p class="muted" data-i18n="tagline"></p>
<div class="row">
<div class="stat"><span data-i18n="sites"></span><b id="stSites">-</b></div>
<div class="stat"><span data-i18n="running"></span><b id="stRun">-</b></div>
<div class="stat"><span data-i18n="visits"></span><b id="stVisits">-</b></div>
<div class="stat"><span data-i18n="dataSize"></span><b id="stData">-</b></div>
<div class="stat"><span data-i18n="uptime"></span><b id="stUp">-</b></div>
</div>
<p id="env" class="muted"></p></div>

<div class="card tabs">
<button class="on" onclick="tab('sites',this)" data-i18n="tabSites"></button>
<button onclick="tab('pay',this)" data-i18n="tabPay"></button>
<button onclick="tab('db',this)" data-i18n="tabDb"></button>
<button onclick="tab('move',this)" data-i18n="tabMove"></button>
<button onclick="tab('mon',this)" data-i18n="tabMon"></button>
<button onclick="tab('set',this)" data-i18n="tabSet"></button>
</div>

<div id="tab-sites">
<div class="card"><h3 data-i18n="uploadTitle"></h3>
<input type="file" id="zip" accept=".zip"><input id="zipName" data-i18n-ph="siteNamePh">
<button onclick="up()" data-i18n="uploadBtn"></button>
<p class="muted" data-i18n="uploadNote"></p></div>
<div id="siteList"></div>
</div>

<div id="tab-pay" style="display:none"><div class="card"><h3 data-i18n="payTitle"></h3>
<p><span data-i18n="wxQR"></span> <input type="file" id="wx" accept="image/*"><button onclick="qr('wechat',wx)" data-i18n="save"></button> <span id="wxs"></span></p>
<p><span data-i18n="aliQR"></span> <input type="file" id="ali" accept="image/*"><button onclick="qr('alipay',ali)" data-i18n="save"></button> <span id="alis"></span></p>
<p class="muted" data-i18n="payNote"></p></div></div>

<div id="tab-db" style="display:none"><div class="card"><h3 data-i18n="dbTitle"></h3>
<p id="dbState"></p>
<button class="green" onclick="act('/api/mysql?action=start')" data-i18n="dbStart"></button>
<button class="gray" onclick="act('/api/mysql?action=stop')" data-i18n="dbStop"></button>
<p class="muted" data-i18n="dbNote"></p></div></div>

<div id="tab-move" style="display:none"><div class="card"><h3 data-i18n="moveTitle"></h3>
<p><span data-i18n="exportLabel"></span><input id="movePass" type="password" data-i18n-ph="movePassPh">
<button onclick="exportAll()" data-i18n="exportBtn"></button></p>
<p><span data-i18n="importLabel"></span><input type="file" id="pack"><input id="impPass" type="password" data-i18n-ph="impPassPh">
<button onclick="importAll()" data-i18n="importBtn"></button></p>
<p class="muted" data-i18n="moveNote"></p></div></div>

<div id="tab-mon" style="display:none"><div class="card"><h3 data-i18n="monTitle"></h3>
<p id="monState" class="muted"></p><pre id="logBox"></pre>
<button class="gray" onclick="loadLogs()" data-i18n="refresh"></button></div></div>

<div id="tab-set" style="display:none">
<div class="card"><h3 data-i18n="langTitle"></h3>
<div class="setrow"><label data-i18n="langLabel"></label>
<select id="langSel" onchange="setLang(this.value)">
<option value="zh">中文</option><option value="en">English</option><option value="ja">日本語</option></select></div>
<p class="muted" data-i18n="langNote"></p></div>
<div class="card"><h3 data-i18n="appearance"></h3>
<div class="setrow"><label data-i18n="modeLabel"></label><select id="bgMode" onchange="saveBg()">
<option value="light" data-i18n="modeLight"></option><option value="dark" data-i18n="modeDark"></option><option value="auto" data-i18n="modeAuto"></option></select></div>
<div class="setrow"><label data-i18n="colorLabel"></label><select id="bgColor" onchange="saveBg()">
<option value="fresh" data-i18n="colorFresh"></option><option value="bluepurple" data-i18n="colorBluePurple"></option>
<option value="warm" data-i18n="colorWarm"></option><option value="mint" data-i18n="colorMint"></option><option value="rose" data-i18n="colorRose"></option></select></div>
<div class="setrow"><label data-i18n="animLabel"></label><label style="min-width:0;font-weight:400"><input type="checkbox" id="bgAnim" onchange="saveBg()"> <span data-i18n="animOn"></span></label></div>
<div class="setrow"><label data-i18n="speedLabel"></label><select id="bgSpeed" onchange="saveBg()">
<option value="0.5" data-i18n="speedSlow"></option><option value="1" data-i18n="speedNormal"></option><option value="2" data-i18n="speedFast"></option></select></div>
<p class="muted" data-i18n="appearanceNote"></p></div>
<div class="card"><h3 data-i18n="settings"></h3>
<p><span data-i18n="adminLabel"></span><input id="adminPass" type="password" data-i18n-ph="newAdminPh">
<button onclick="saveAdmin()" data-i18n="save"></button> <span id="adminState"></span></p>
<p class="muted" data-i18n="settingsNote"></p></div></div>
</div>
` + i18nJS + `
<script>
var S=null;
function tab(id,btn){for(let x of['sites','pay','db','move','mon','set'])document.getElementById('tab-'+x).style.display=x==id?'':'none';
for(let b of document.querySelectorAll('.tabs button'))b.classList.remove('on');btn.classList.add('on');if(id=='mon')loadLogs()}
function esc(s){return String(s??'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
async function load(){S=await(await fetch('/api/state')).json();window.S=S;
document.title=t('title');
ver.textContent=S.version;
stSites.textContent=S.sites.length;stRun.textContent=S.sites.filter(x=>x.running).length;
stVisits.textContent=S.sites.reduce((a,x)=>a+x.visits,0);stData.textContent=S.dataSize;stUp.textContent=S.uptimeMin+' '+t('minutes');
env.innerHTML=t('lanIP')+S.lanIP+'　PHP：'+(S.php?'<span class="ok">'+esc(S.phpVersion)+'</span>':'<span class="bad">'+t('phpNone')+'</span>')
+'　'+t('sshLabel')+(S.ssh?'<span class="ok">'+t('sshOk')+'</span>':'<span class="bad">'+t('sshNone')+'</span>');
wxs.textContent=S.wechatQR?t('saved'):'';alis.textContent=S.alipayQR?t('saved'):'';
dbState.innerHTML='MySQL/MariaDB：'+(S.mysql?(S.mysqlRunning?'<span class="ok">'+t('dbRunning')+'</span>':t('dbDetected')):'<span class="bad">'+t('dbNone')+'</span>');
adminState.textContent=S.hasAdmin?t('adminSet'):t('adminUnset');
monState.textContent=t('memLabel')+S.memMB+t('memUnit')+S.uptimeMin+t('dataLabel')+S.dataSize;
siteList.innerHTML=S.sites.length?S.sites.map(siteCard).join(''):'<div class="card muted">'+t('noSites')+'</div>';
}
function siteCard(x){let n=esc(x.name);
return '<div class="card"><h3>'+n+' '+(x.running?'<span class="badge ok">'+t('stRunning')+'</span>':'<span class="badge bad">'+t('stStopped')+'</span>')
+' <span class="muted">'+(x.isPHP?t('phpSite'):t('staticSite'))+' · '+x.size+' · '+x.visits+t('visitsUnit')+(x.running?' · '+t('ranFor')+x.uptimeMin+' '+t('minutes'):'')+'</span></h3>'
+'<p>'+t('localUrl')+'<a target="_blank" href="'+x.local+'">'+x.local+'</a><br>'+t('lanUrl')+'<a target="_blank" href="'+x.lan+'">'+x.lan+'</a>'
+(x.domain?'<br>'+t('domainLabel')+'http://'+esc(x.domain)+':'+x.port:'')
+(x.tunnelURL?'<br>'+t('tunnelUrl')+'<a target="_blank" href="'+x.tunnelURL+'">'+x.tunnelURL+'</a>'+(x.tunnelChannel?' <span class="muted">('+esc(x.tunnelChannel)+(x.tunnelLatencyMs?' · '+x.tunnelLatencyMs+'ms':'')+(x.tunnelRetries?' · 重连'+x.tunnelRetries+'次':'')+')</span>':''):x.tunnelOn?'<br>'+t('tunnelStarting'):'')
+'</p>'
+'<button class="green" onclick="act(\'/api/start?site='+encodeURIComponent(x.name)+'\')">'+t('start')+'</button>'
+'<button class="gray" onclick="act(\'/api/stop?site='+encodeURIComponent(x.name)+'\')">'+t('stop')+'</button>'
+'<button onclick="tunnel(\''+n+'\',\'on\',\'auto\')">'+t('tunnelOn')+'</button>'
+'<button class="gray" onclick="tunnel(\''+n+'\',\'on\',\'pinggy\')">'+t('tunnelBackup')+'</button>'
+'<button class="gray" onclick="tunnel(\''+n+'\',\'off\',\'\')">'+t('tunnelOff')+'</button>'
+'<button class="gray" onclick="location.href=\'/api/backup-site?site='+encodeURIComponent(x.name)+'\'">'+t('backupSite')+'</button>'
+'<button class="red" onclick="delSite(\''+n+'\')">'+t('deleteSite')+'</button>'
+(x.sqlite.length?'<p class="muted">'+t('sqliteLabel')+x.sqlite.map(d=>esc(d.file)+'（'+d.size+'）').join('、')+'</p>':'')
+'<details><summary>'+t('siteSettings')+'</summary>'
+'<p>'+t('port')+' <input id="port-'+n+'" type="number" value="'+x.port+'" style="width:90px">'
+' '+t('domain')+' <input id="domain-'+n+'" value="'+esc(x.domain)+'" placeholder="'+t('domainPh')+'">'
+' '+t('cfToken')+' <input id="cf-'+n+'" type="password" placeholder="'+(x.hasCFToken?t('cfSavedPh'):t('cfPh'))+'"></p>'
+'<p>'+t('accessPass')+' <input id="ap-'+n+'" type="password" placeholder="'+(x.hasAccessPass?t('accessSetPh'):t('accessPh'))+'">'
+' <label><input id="auto-'+n+'" type="checkbox" '+(x.autoStart?'checked':'')+'> '+t('autoStart')+'</label></p>'
+'<button onclick="saveSite(\''+n+'\')">'+t('saveSettings')+'</button>'
+'<button class="gray" onclick="act(\'/api/domain-sync?site='+encodeURIComponent(x.name)+'\')">'+t('syncDomain')+'</button>'
+'<p class="muted">'+t('domainNote')+'</p>'
+'</details></div>'}
async function act(u){alert(await(await fetch(u)).text());load()}
async function up(){if(!zip.files[0])return alert(t('pickZip'));let fd=new FormData();fd.append('zip',zip.files[0]);fd.append('name',zipName.value);alert(await(await fetch('/api/upload',{method:'POST',body:fd})).text());load()}
async function qr(k,el){if(!el.files[0])return alert(t('pickQR'));let fd=new FormData();fd.append('img',el.files[0]);alert(await(await fetch('/api/payqr?kind='+k,{method:'POST',body:fd})).text());load()}
async function tunnel(n,a,ch){alert(await(await fetch('/api/tunnel?site='+encodeURIComponent(n)+'&action='+a+'&channel='+ch)).text());setTimeout(load,3000);load()}
async function delSite(n){if(confirm(t('confirmDelete').replace('{n}',n)))act('/api/delete?site='+encodeURIComponent(n))}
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
async function importAll(){if(!pack.files[0])return alert(t('pickPack'));let fd=new FormData();fd.append('pack',pack.files[0]);fd.append('password',impPass.value);
alert(await(await fetch('/api/import-all',{method:'POST',body:fd})).text());load()}
async function saveAdmin(){let fd=new FormData();fd.append('adminPassword',adminPass.value);
alert(await(await fetch('/api/settings',{method:'POST',body:fd})).text());load()}
async function loadLogs(){logBox.textContent=t('loading');let l=await(await fetch('/api/logs')).json();logBox.textContent=l.join('\n')||t('noLogs')}
function loadBg(){let b={};try{b=JSON.parse(localStorage.getItem('ps-bg')||'{}')}catch(e){}
bgMode.value=(b.mode=='dark'||b.mode=='auto')?b.mode:'light';bgColor.value=b.color||'fresh';bgAnim.checked=b.anim!==false;bgSpeed.value=String(b.speed||1)}
function saveBg(){let b={mode:bgMode.value,color:bgColor.value,anim:bgAnim.checked,speed:parseFloat(bgSpeed.value)};
try{localStorage.setItem('ps-bg',JSON.stringify(b))}catch(e){}
let m=b.mode;if(m=='auto')m=matchMedia('(prefers-color-scheme: dark)').matches?'dark':'light';
document.documentElement.dataset.mode=m;document.documentElement.dataset.color=b.color;
document.documentElement.style.setProperty('--speed',b.speed);
document.documentElement.classList.toggle('no-anim',!b.anim)}
loadBg();applyLang();load();setInterval(load,15000);
</script></body></html>`
