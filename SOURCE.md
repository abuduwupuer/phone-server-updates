# 手机服务器 APP 源码（开源）

本仓库是手机服务器 APP 的更新发布仓库，源码以公开 Release 资产形式发布：

- **源码包**：[phone-server-source-v2.10.9.zip](https://github.com/abuduwupuer/phone-server-updates/releases/download/source-v2.10.9/phone-server-source-v2.10.9.zip)
- **版本**：v2.10.9（与当前正式版 APK 同版）
- **许可证**：MIT（见源码包内 `LICENSE`，版权人 abuduwupuer）。可以自由使用、修改、商用、再分发，保留版权声明即可。第三方原生组件各自保留原许可证。

## 源码包内容

`app/src`（Java 源码与资源）、`scripts/`（构建/测试脚本）、`docs/`、`tests/`、`README.md`、`README-OPEN-SOURCE.md`、`LICENSE`、`.gitignore`。

不含：签名文件、任何密钥/令牌/密码、模板预置数据库、用户数据、构建产物，以及大体积原生预编译组件（PHP、MariaDB、Nginx/Lighttpd/Apache、OpenJDK、cloudflared 等 arm64 二进制）。这些组件的来源、版本与获取/交叉编译方式见源码包内 `README-OPEN-SOURCE.md` 的「原生组件来源与许可」与「构建」两节。

## 构建方式

纯 Java、无 Gradle：JDK 17 + Android SDK（platforms/android-35、build-tools/35.0.0），运行 `scripts/build-apk.sh`。补齐原生组件后可复现完整 APK；只编译 Java 层可先跑 `scripts/test-core.sh` 做桌面测试。

## 说明

- 正式版 APK 与更新清单在各 `vX.Y.Z` Release 中，APP 内置更新读取 latest Release；源码 Release 标记为预发布，不影响软件内更新。
- 自行构建的 APK 签名与官方版不同，不能覆盖安装官方版，数据也不会互通。
