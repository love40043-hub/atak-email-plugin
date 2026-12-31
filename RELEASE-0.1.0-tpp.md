# ATAK 邮件插件 0.1.0 — TPP 提交包

版本号 `0.1.0`（`versionCode 1100`），构建目标 ATAK-CIV 5.6.0。
包名 `com.atakmap.plugins.atakemail`，minSdk 21 / targetSdk 34 / compileSdk 36。

## 用途

两台互不连通、各自能上网的 ATAK，经邮箱（SMTP/IMAP）点对点收发纯文字与坐标，
不依赖 TAK Server，也不要求公网 IP。邮件在邮箱侧中转，ATAK 内表现为原生会话与联系人。

## 本版功能

- **发送（SMTP）**：在原生邮件会话内发送，插件接管 SMTP 投递；支持中文正文。
- **接收（IMAP）**：自动收新邮件、不拉历史旧邮件；收信范围可按封数/天数配置；
  兜底打通会话打开与联系人入库。
- **地址簿双向同步**：与原生 `saEmailAddress` 双向同步，联系人在顶层列表与分组内不重复。
- **坐标链路**：来信携带的坐标在地图上落点，落点为信封 @ 图标 + 蓝底（#42A5F5）
  内缩背板；落点专用图标与应用图标分离；落点分组注册进 Overlay。
- **凭据**：授权码支持手动填写，或从本地 TXT 文件读取。
- **自检**：设置页连通性自检（SMTP/IMAP 探测）；总开关；卸载重装后清理旧配置残留。
- **依赖**：`com.sun.mail:android-mail:1.6.7`；`main.jar` 为 compileOnly。

## 提交包内容（目录 `0.1.0-tpp/`）

| 文件 | 说明 |
| --- | --- |
| `ATAK-Plugin-Email-0.1.0-civ-release.apk` | 发行证书签名 release 包（与 APRS-IS Feed 同一套发行身份） |
| `ATAK-Email-Plugin-0.1.0-civ-5.6.0-source-clean.zip` | 源码干净归档（无密钥库、无构建产物、无 SDK 二进制） |
| `发行版签名信息.txt` | 证书指纹与签名口径说明 |
| `SHA256SUMS.txt` | APK 与源码包 SHA-256 校验值 |
| `TPP-校验记录.txt` | 独立重建、重签与反查校验记录 |

## 验证记录

- 本机 `clean assembleCivRelease` 通过（约 1m23s，无 error）。
- `zipalign -c 4` exit 0；`apksigner verify` 通过，v1 + v2 真，v3/v4 未启用。
- 证书主体 `CN=<redacted>, OU=APRS-IS Feed Plugin, O=love40043-hub…`（与 APRS-IS Feed 同一发行证书），
  SHA-256 `3239fbf56a04d2f49fb8ef6d1d63bb3aeb7e15a533d773ece820f5bee8499318`。
- APK 404,209 字节，SHA-256
  `700363d12a9ecdd8920ea64383b1123e2d829373334a9d3ccdc96d3967cc6aed`。
- 源码包 390,625 字节，SHA-256
  `be41cf4b9870bc6edfd07d9d5d093c2628d5ff25336a16032b7ca4055e2ef386`。
- 反查 dex：`EmailMapOverlay`、`EmailChatBridge`、`AtakEmailLifecycle`、
  `whitelist_only`、`install_tag`、`verifyFreshInstall`、`ic_marker_blue`、
  `readAuthFile`、`cleanAuthCode`、`imap_last_uid`、`AddressBook` 均命中；
  `assets/plugin.xml` 描述符 `impl=AtakEmailLifecycle`，`singleton=true`。
- 独立源码包重建通过，详见 `TPP-校验记录.txt`。

## 签名口径

本提交包使用与 APRS-IS Feed 插件同一套自有发行证书签名（`release-keystore.jks`，
PKCS12 / 别名 `aprsfeed` / RSA 3072），指纹可直接用于 TPP 白名单登记。
TPP 流程：门户先按 SHA-256 登记证书 → 源码包推进 TPP 源码仓云编译 → 拿回 APK
跑 `tools/sign-release.ps1` 重签 → 上传审核。详见 `发行版签名信息.txt`。

## 已知限制

- 落点为信封 @ 图标 + 背板，未做标准友军菱形；坐标取来信携带的值。
- 只收新邮件，不拉历史；无二维码名片、无插件自建消息页、无单独省电模式、无地图链接。
- 网易安全通知类邮件存在每轮重复解析的情况（去重键为空，待修）。
- GB2312/GBK 旧邮件编码兜底尚未覆盖；bridge 诊断日志待清理。
- 对端机型双向落点需在装上本包后实测验证。
