# 应用内更新（v2.6.5 起）

用户嫌每次在聊天里下载 APK、手动安装太麻烦。v2.6.5 起 APP 内
就能更新：检查新版本 → 后台下载（进度条 + 通知、断点续传、
可只用 Wi-Fi）→ 校验通过 → 自动打开系统安装页面。下载前自动
整站备份快照；覆盖安装保留全部网站数据。

v2.9.3 起下载断流自动续传：流中断/超时/连接重置/5xx/签名
链接过期（403）自动重试 5 次（退避 2/4/8/16/30 秒），每轮
重开原始 apkUrl 拿新签名链接、手动跟重定向并在每一跳重发
Range 从 .part 已下部分接着下；416 且已下满去校验、尺寸
不对删包重下；进度显示「网络中断，正在自动续传（第 N / 5
次）」。全部失败才弹窗：中文说明（英文原文只进日志）+
已下载百分比 +「继续下载」按钮。注意旧版（≤v2.9.2）下载器
没有自动续传，升到 v2.9.3 这一次可能要手动装 APK。

**安卓限制（对用户说清）**：普通 APP 不能静默安装。最后系统
会弹安装确认，用户点一下「安装」；第一次还要在系统设置里
允许本应用「安装未知应用」（APP 里有按钮一键跳过去，只开
一次）。除此之外全自动。

## 更新清单 manifest.json

v2.6.7 起固定托管在 GitHub 仓库 abuduwupuer/phone-server-updates
的 release 里。APP 内置固定清单地址
https://github.com/abuduwupuer/phone-server-updates/releases/latest/download/manifest.json
v2.10.2 起这是唯一地址：更新设置里不再显示/可改地址（用户要求
删入口，别人装了也看不到改不了），旧版已保存的自定义地址首次
读取即清除，深链携带的地址参数一律忽略。清单格式：

```json
{
  "versionCode": 41,
  "versionName": "2.6.6",
  "apkUrl": "https://<临时存储直链>/phone-server-debug.apk",
  "sha256": "<APK 文件的 SHA-256，64 位十六进制>",
  "size": 135201174,
  "notes": "这次改了什么（人话，弹窗里显示）",
  "minVersionCode": 39
}
```

- `versionCode` 必须大于已装版本才提示更新；不高于当前不更新。
- `apkUrl` 必须是 https（http 只允许 127.0.0.1 本地测试），
  否则 APP 拒绝。
- `sha256`/`size` 与下载文件对不上 → 删文件、拒绝安装。
- 安装前还校验：包名必须是 `com.phoneserver.app`、签名证书
  必须和已装 APP 一致、包内 versionCode 必须等于清单且大于
  当前。任何一项不对都不装。
- APK 上限 500 MB，清单上限 64 KB。
- `minVersionCode`：低于它的已装版本更新弹窗标为建议直接
  更新（仍可下载）；0 = 无下限。

## 多线路更新（v2.10.5 起，不开 VPN 也能更新）

更新文件托管在国外，国内直连慢/断，用户问是否必须开 VPN。
v2.10.5 起检查与下载都走多条内置线路，界面不显示任何地址：

- 检查：8 条清单来源并行问（jsDelivr fastly/testingcf、
  statically 读同步到仓库 main 根目录的 manifest.json、
  gh.monlor.com / gh.dpik.top / gh-proxy.org 镜像前缀、
  GitHub 直连、raw 直连），连接超时 6 秒、总限 12 秒，
  取 versionCode 最大者（CDN 缓存滞后不藏新版），同版
  SHA-256 多数票。全灭才中文报错。
- 下载：manifest 新增可选 `mirrors` 数组（旧版忽略；
  publish-update.py 按 UpdateCore.MIRROR_PREFIXES 自动生成：
  gh.monlor.com、gh.dpik.top、gh-proxy.org、gh.sixyin.com、
  ghproxy.vip、ghproxy.net）。顺序镜像→直连→生成前缀，
  一条断流/超时换下一条、同 .part 偏移 Range 续传，
  404 线路本轮拉黑，3 轮退避；进度显示「正在换备用
  线路（第 N 条）」。旧 manifest 无 mirrors 也能生成前缀。
- 安全底线不变：任一线路的字节都过 SHA-256/大小/包名/
  签名证书校验，镜像篡改装不上。公开镜像可能失效，
  多条互备；最终兜底仍是聊天发 APK。
- 发版多一步：publish release 后
  `github_updates.py put-file build/outputs/manifest.json manifest.json`
  同步到 main 根目录，再访问
  `https://purge.jsdelivr.net/gh/abuduwupuer/phone-server-updates@main/manifest.json`
  清 CDN 缓存。注意 ≤v2.10.4 旧版只有直连一条线，
  升到 v2.10.5 这一次可能仍需 VPN 或聊天 APK。
- 2026-12-26 沙箱实测：8 条清单线路全返回新版
  （fastly 清缓存后恢复），6 条镜像+直连 APK Range 206。
  沙箱网络≠国内真机，待用户关 VPN 真机验证。

## 用户怎么收到更新（三条路，任一即可）

1. **软件内检查**（首选）：我的 → 常用 → 软件更新 → 检查更新，
   地址内置、不用填，有新版弹「下载并安装」。
2. **深链**：聊天里发 `phoneserver://update`（旧形式带
   `?manifest=` 参数也能点，参数会被忽略），用户点开 → APP
   打开并立刻按内置地址检查。https 兜底形式
   `https://phoneserver.app/update`（域名未持有、未做
   autoVerify，系统会弹应用选择）。
3. **自动检查**：APP 每天自动检查一次，有新版发通知，点通知
   进 APP 下载。开关在「更新设置」里（只剩自动检查默认开、
   只用 Wi-Fi 下载默认关两个开关，v2.10.2 起无地址输入框）。

「软件更新」卡显示当前版本、「检查更新」「更新设置」两个按钮，
界面任何地方不显示更新地址/仓库名。

## 每次发版步骤（发布者，GitHub 固定流程）

前置：连接 custom.github-updates 里存有 fine-grained token，
范围仅选仓库 phone-server-updates、权限 Contents = Read and
write。token 只经安全入口存入，绝不写文件/日志/聊天。
注意用户有两个账号：仓库与 token 必须同属 abuduwupuer
（abudu254415 同名仓库建 release 返回 403）。空仓库不能建
release（422 Repository is empty），先跑 helper init 写 README。
2026-12-25 已按此发布 v2.6.7 并公开验证通过。

1. 改版本号（AndroidManifest versionCode +1、versionName），
   跑 `bash scripts/test-core.sh`，`bash scripts/build-apk.sh`。
2. 生成清单（apkUrl 指向本次 release 的 asset）：
   `python3 scripts/publish-update.py --apk build/outputs/phone-server-debug.apk --apk-url https://github.com/abuduwupuer/phone-server-updates/releases/download/v<版本>/phone-server-debug.apk --notes "这次改了什么" --min-version-code 40 --manifest-url https://github.com/abuduwupuer/phone-server-updates/releases/latest/download/manifest.json`
3. 先无害读验证，再发布（helper 先查 tag 是否已有 release、
   asset 是否已存在且大小一致，不重复不确定写操作）：
   `python3 ~/workspace/custom-connectors/custom.github-updates/bin/github_updates.py verify`
   `python3 ~/workspace/custom-connectors/custom.github-updates/bin/github_updates.py init`（空仓库时）
   `python3 ~/workspace/custom-connectors/custom.github-updates/bin/github_updates.py publish --tag v<版本> --name "手机服务器 v<版本>" --notes "<说明>" build/outputs/phone-server-debug.apk build/outputs/manifest.json`
4. 公开验证（无凭证）：GET latest/download/manifest.json 应
   重定向到本次 release asset 且内容为新版；对 APK asset 做
   HEAD/Range，大小与清单 size 一致。APP 下载代码跟随重定向
   （UpdateManager.open setInstanceFollowRedirects(true)），
   manifest 与 APK 的 GitHub 重定向都能跟。
5. 聊天里告诉用户点「检查更新」即可（地址内置、界面不显示）；
   也可发深链 `phoneserver://update` 点开直接检查（旧带参数
   形式参数被忽略）。用户点「下载并安装」→ 系统页点「安装」。
   完成。注意 ≤v2.9.2 旧下载器无断流自动续传，升 v2.9.3+
   这一次若下载中断需重试或手动装 APK。

注意：签名证书绝不能换（APP 校验与已装一致才装）；release
asset 文件名固定 phone-server-debug.apk 与 manifest.json，
latest/download 才能稳定指向最新版。
