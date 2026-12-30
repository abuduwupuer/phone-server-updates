# Phone Server 开源说明（MIT）

本仓库公开 Phone Server 手机版与电脑版，MIT 许可证，见 LICENSE。

## 手机版（Android）
- 最新正式版 APK 与更新清单在 Releases 的 latest（当前 v4.2.7）。
- 源码包 phone-server-source-v4.2.7.zip 在 open-source-2026-12-30 预发布中。
- 源码包排除签名文件、密钥、令牌、模板数据库与大型预置二进制，不能单独复现官方 APK。

## 电脑版（Windows）
- 程序 PhoneServer-Windows.exe（v2.0.0，Windows 64 位单文件）与源码包 phone-server-windows-source-v2.0.0.zip 在同一预发布中。
- 电脑版源码也在仓库 windows/ 目录（main.go、ui.go、go.mod、使用说明.txt）。

## 分支
- main：更新清单 manifest.json、ad.json 与开源说明文件。
- dev：手机版开发源码同步。
