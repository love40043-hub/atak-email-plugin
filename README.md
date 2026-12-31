# ATAK 邮件插件 — 独立 ATAK 插件

两台位于不同网络、互不可达的 ATAK 设备，只要各自能访问邮箱服务器，就能经邮箱点对点互发纯文字消息与坐标，不需要 TAK Server、不需要公网 IP、不需要 VPN 或中间转发节点。邮箱服务器充当双方都可达的存储转发点。

- 显示名：**邮件**
- 版本：**0.1.0**（versionCode 1100）
- 包名 / namespace：`com.atakmap.plugins.atakemail`
- 插件扩展入口：`assets/plugin.xml` → `com.atakmap.plugins.atakemail.AtakEmailLifecycle`
- ATAK 兼容：CIV 5.6.0（minSdk 21 / targetSdk 34）
- 协议依赖：`com.sun.mail:android-mail:1.6.7`（Android 裁剪版 JavaMail，处理 Base64/QP、UTF-8/GBK 头与正文）

## 功能总览

| 能力 | 说明 |
|---|---|
| 点对点收发 | 经 SMTP 发信、IMAP 收信，消息进 ATAK 原生单聊会话；插件不自建消息页/气泡 |
| 原生会话接管 | 联系人选「邮件」后由插件接管发送，ATAK 跳过默认网络投递；收信注入原生会话列表、未读角标、通知与地图落点 |
| 身份同步 | 本机邮箱与 ATAK 原生 `saEmailAddress` 双向同步 |
| 邮件地址簿 | 联系人↔邮箱映射，可从 ATAK 联系人挑选或手动输入；区分 ATAK 来源 / 手动 / 自动临时映射 |
| 白名单 | 「只收白名单」开关：开启后仅接收地址簿内发件人，簿外邮件丢弃；关闭时任何发件人可收，陌生发件人自动建临时映射 |
| 坐标链路 | 发信可附带自身坐标；带坐标的来信在本机地图显示对端信封落点，落点保留时长可配（含不过期） |
| 授权码录入 | 设置页手动输入，或从本地 `.txt` 文件读取（自动去 BOM/空白/包裹引号/冒号前缀） |
| 收信范围 | 按拉取封数 / 天数配置；默认只收新邮件，不补拉历史；提供手动补拉入口 |
| 连通性自检 | 分别测试 SMTP / IMAP，区分域名解析失败、连接被拒、超时、TLS 握手失败、认证失败 |
| 配置清理 | 卸载重装后自动识别新装状态并清空残留配置，避免旧邮箱/授权码遗留 |

## 数据流

```
【发】ATAK 原生会话输入框 → 选联系人 → 选「邮件」
        → PluginConnector 广播（ATAK 跳过网络投递）
        → 插件组 MIME（text/plain + application/json）→ 队列 → SMTP 投递 → 回写状态

【收】IMAP 服务器 → 收信线程拉取新 UID → 解析 MIME → 取 JSON 段 → 校验信封
        → 构造 b-t-f（GeoChat）CoT → 广播 NEW_CHAT_MESSAGE
        → ATAK 内部入库 → 会话刷新 → 通知 → 地图落点
```

两条链路都不直接写 ATAK 数据库、不绘制聊天 UI；插件只在两端做格式转换。

## 源码结构

```
app/src/main/java/com/atakmap/plugins/atakemail/
├── AtakEmailLifecycle.java     # 插件生命周期（plugin.xml 入口）
├── AtakEmailMapComponent.java  # 地图组件：注册/注销落点 Overlay，新装清残留
├── AtakEmailTool.java          # 工具栏快捷图标
├── EmailSettingsReceiver.java  # 设置面板（纯代码 UI）：身份/服务器/收信/发信/地址簿/白名单
├── EmailChatBridge.java        # 收发编排：会话接管、入站解析、白名单判定、建点/刷新/过期清理
├── EmailMapOverlay.java        # 落点分组 Overlay（DefaultMapGroupOverlay 子类）
├── EmailPrefs.java             # 偏好读写、新装检测与配置清理
├── AddressBook.java            # 地址簿：Entry(uid/email/callsign/source) 存取与匹配
├── MailProbe.java              # SMTP/IMAP 连通性自检
├── MailTransport.java          # SMTP 发送 / IMAP 收取传输层
├── MailMessage.java            # 邮件与 JSON 信封模型
├── MailPresets.java            # 按邮箱域名带出的 SMTP/IMAP 预设
```

## 本地构建

SDK 文件来自 `D:\ATAK\ATAK-CIV-5.6.0-SDK`：

```
app/libs/atak-civ/main.jar            # ATAK-CIV 5.6.0 API（compileOnly）
app/libs/atak-civ/android_keystore    # SDK 演示签名（tnttnt / wintec_mapping）
gradle/takdev/atak-gradle-takdev.jar  # takdev 构建插件
```

需要 JDK 17 + Android SDK（compileSdk 36 / targetSdk 34）。

```bash
./gradlew assembleCivDebug            # debug 包
./gradlew assembleCivRelease           # release 包
```

本机无 takrepo 凭据时，R8 的 `-applymapping` 缺官方混淆映射，可用空映射占位（仅本机验证，不用于正式提交）：

```powershell
./gradlew assembleCivRelease -Dorg.gradle.jvmargs="-Xmx2048m" "-Datak.proguard.mapping=D:/Doubao/tmp/empty-mapping.txt"
```

## 签名与 TPP 提交

release 签名按以下顺序取密钥：

1. 仓库根 `keystore.properties` 存在 → 用其中 `storeFile / storePassword / keyAlias / keyPassword`（该文件与 `*.jks` 均在 `.gitignore` 内，不入库）；
2. 不存在 → 回落 `app/libs/atak-civ/android_keystore`（SDK 演示证书 `O=WinTec Arrowmaker`），仅用于调试，保证他人 clone 后仍能构建。

发行密钥（本机存放，不在仓库里；与 APRS-IS Feed 插件同一套）：

```
D:\Doubao\APRS-IS-Feed-keys\release-keystore.jks   # PKCS12 / 别名 aprsfeed / RSA 3072 / 10000 天
keystore.properties                                 # 口令与路径（仓库根，不入库）
```

TAK.gov 白名单登记用证书指纹：

```
证书主体  CN=<redacted>, OU=APRS-IS Feed Plugin, O=love40043-hub, L=Zhengzhou, ST=Henan, C=CN
SHA-256   32:39:FB:F5:6A:04:D2:F4:9F:B8:EF:6D:1D:63:BB:3A:EB:7E:15:A5:33:D7:73:EC:E8:20:F5:BE:E8:49:93:18
SHA-1     B9:B2:7E:2A:F5:17:D6:9C:98:30:94:A1:4C:B7:CC:E0:29:84:02:0B
```

> 密钥库一旦丢失就无法给后续版本做覆盖升级，必须连 `keystore.properties` 一起离线备份。

构建与签名：

```bash
# 1) 有 takrepo 凭据（TPP 官方流水线 / 已接入 ATAK SDK 内网仓库）时，直接出正式发行包
./gradlew assembleCivRelease

# 2) 没有 takrepo（本机 / 云端编译拿回来的 APK）时，用脚本重签
pwsh -File tools/sign-release.ps1 -InputApk <待签名.apk> -OutApk <输出.apk>
```

`tools/sign-release.ps1` 自动 zipalign（4 字节）+ apksigner（v1 + v2，v3/v4 关闭）+ 打印证书指纹，
口令从 `keystore.properties` 读取，不落在命令行历史里。

TPP 提交顺序：先在 tak.gov 插件门户用上面的 SHA-256 登记证书 / 申请白名单 →
再把 `ATAK-Email-Plugin-0.1.0-civ-5.6.0-source-clean.zip` 推进 TPP 源码仓触发云编译 →
拿回 APK 跑一次 `sign-release.ps1` 重签 → 上传 APK 走白名单审核。

## 已知限制

- 只做纯文字 + 坐标；图片、文件、语音不支持。
- JavaMail 不支持 IMAP IDLE 长连接推送，收信为短轮询/手动拉取。
- 单账号，不做多账号。
- 邮件在服务器上明文可读；TLS 只保护设备到服务器一段，不提供端到端加密。
- 邮箱地址是自由文本，不作为身份凭证，插件不做发件人身份认证。
