# 3.0 体检与修复记录（2026-12-27）

## 已修复
| 级别 | 问题 | 修复 |
|---|---|---|
| 高 | 网站访问密码限流可绕过：锁定后猜对仍返回 200 | 先查限流再验密码（局域网 20 次/分钟，本机回环即隧道 60 次/分钟） |
| 高 | 收款通知并发或跨 90 秒分桶时可能重复回调 | 进行中占位 + 滑动窗口去重（AttemptGate） |
| 中 | 静态请求带请求体时，残留内容被当成下一个请求 | 响应后关闭连接 |
| 中 | FTP 重新连接即可无限试密码 | 按来源 IP 限流（20 次/分钟） |
| 中 | 应用内更新后网站停止，需手动启动 | 监听 MY_PACKAGE_REPLACED 恢复 |
| 低 | 任意页面按返回键直接退出 | 非首页先回首页 |

## 验证
- 通过：TestHardening 23、TestHttpSecurity、TestV2Features 140、TestJavaProject 157。
- TestMain 432 通过、2 失败（修改前相同）：QR 用例受临时 ZXing 桩影响；另一项推测为缺少内置模板资源。
- TestV2Integration 中断：源码缺 assets/engines/nginx.conf.tpl。
- 未验证：APK 构建、真机安装、界面、性能。Android 层改动仅做过语法和编译错误对比检查。

## 权限与组件
导出组件仅 MainActivity、BootReceiver、PayWatchService（受系统绑定权限保护）；两个 Provider 未导出；
明文流量仅放行本机回环。REQUEST_INSTALL_PACKAGES 与电池优化白名单权限在应用商店上架时受限。

## 未处理的风险
- 构建脚本使用本地生成的 debug 密钥签名；换机构建会导致无法覆盖安装。应改用固定的发布密钥。
- 网站密码走 HTTP Basic、FTP 为明文，局域网内可被抓包。
- 启动时从 GitHub 拉取远程广告配置（AdManager），应在隐私说明中告知。
- ServerService.onDestroy 在主线程停止服务器和隧道，有 ANR 可能。
- MainActivity.java 约 345KB，建议按页面拆分。
- 第三方依赖未做漏洞库比对。
