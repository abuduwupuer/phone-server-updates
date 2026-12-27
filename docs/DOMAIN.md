# 域名配置（v1.2.0 新增）

底部「域名」页里有两种模式，一键切换。切换时如果外网通道开着，APP 会自动停掉旧通道、用新模式重新开启。

## 模式一：没有域名（自动生成网址）

- 不用注册任何账号，点「开启外网访问」就自动生成
  外网网址（v1.5 起依次尝试 Pinggy、localhost.run、Serveo、Cloudflare、bore 多个免费通道）。
- 网址可以复制、分享，还有二维码，别人扫码就能打开。
- **缺点：每次关闭再开启、或手机重启后，网址都会变**（随机生成）。
  适合临时分享、自己测试。
- 免费通道可能被限速，没有可用性保证。

## 模式二：我有域名（固定网址）

有自己的域名后，网址固定不变，例如 `https://www.example.com`。
前提：域名要托管到 Cloudflare（免费），并用 Cloudflare 的命名隧道。

### 一步步配置

1. **域名托管到 Cloudflare**：注册 Cloudflare 账号 → 添加你的域名 →
   按提示把域名注册商那里的 DNS 服务器改成 Cloudflare 给的两个地址 →
   等待生效（几分钟到几小时）。
2. **创建隧道**：打开 Cloudflare 控制台 → Zero Trust → Networks →
   Tunnels → Create a tunnel → 选 Cloudflared → 给隧道起个名字。
3. **绑定域名**：在隧道里添加 Public Hostname：
   - Subdomain 填 `www`（或留空用主域名）
   - Domain 选你的域名
   - Service 类型选 `HTTP`，地址填 `localhost:8080`
     （端口要和 APP「服务器」页里设置的端口一致，默认 8080）
4. **复制 Token**：创建隧道时页面会显示一串安装命令，里面
   `--token` 后面那串长字符就是 Tunnel Token，复制它。
5. **粘贴到 APP**：底部「域名」页 → 选「我有域名」→ 填域名
   （如 `www.example.com`）→ 粘贴 Token → 点
   「保存并用固定域名开启」。

之后固定网址就是 `https://www.example.com`，重启手机也不会变。
页面上还有「检查域名 DNS」和「检查 HTTPS 是否能打开」两个按钮，
可以自己验证配置对不对。

### Token 安全

- Token 用 Android Keystore 加密保存，界面只显示掩码
  （如 `eyJh••••••9f2c`），日志里绝不打印。
- 启动通道时 Token 只通过环境变量传给 cloudflared，不出现在
  命令行参数里。
- 点「删除域名配置」会彻底清除 Token，并切回无域名模式。
- Token 相当于你隧道的钥匙，不要发给别人；怀疑泄露就去
  Cloudflare 控制台删掉隧道重建。

### 常见问题

- **域名校验不过**：只填域名本身，不要带 `https://` 和路径
  （APP 会自动去掉，但填对更稳）；不能填 IP 地址；
  不能填 `*.trycloudflare.com`（那是免费模式的）。
- **DNS 查不到**：域名还没托管到 Cloudflare，或刚改完 DNS 还没生效，
  等一会儿再查。
- **HTTPS 打不开（530/1033）**：隧道没连上。确认 APP 里外网通道是
  「已开启」、Token 没填错、手机联网正常。
- **HTTPS 打不开（502）**：隧道通了但手机上的服务器没响应，
  确认服务器已启动、Cloudflare 里填的端口和 APP 端口一致。
- **改了 APP 端口**：记得同步改 Cloudflare 隧道里 Public Hostname
  的端口。
