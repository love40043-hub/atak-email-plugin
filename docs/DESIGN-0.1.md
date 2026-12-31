# ATAK 邮件插件 0.1 详细设计

> 版本：0.1 设计稿
> 日期：2026-12-05
> 目标 ATAK 版本：CIV 5.6.0（SDK ff63048 / 1762590630）
> 状态：方案阶段，本文不含实现代码

---

## 1. 目标与边界

### 1.1 v1 要解决的事

两台位于不同网络、互不可达的 ATAK 设备，只要各自能访问邮箱服务器，就能点对点互发文字消息。不需要 TAK Server，不需要公网 IP，不需要 VPN，不需要中间的转发节点。

技术上靠一件事：邮箱服务器充当双方都可达的存储转发点。

### 1.2 明确不做

| 项目 | 结论 |
|---|---|
| 离线 RF / Winlink 链路 | 2.x 版本再谈 |
| 插件自有消息页 / 会话页 / 气泡 | 不做，全部使用 ATAK 原生会话 |
| 二维码名片交换 | 不做，地址手动编辑 |
| 图片、文件、语音 | 0.x 不做，只做纯文字 |
| 正文呈现海拔高度 | 不做；CoT 内部仍保留 hae 字段 |
| 依赖 TAK Server | 不做 |

### 1.3 交付形态

ATAK 插件 APK。工具栏一个图标，点开就是设置页。除设置页外插件没有任何自有界面。

---

## 2. 总体架构

```
【收】IMAP 服务器
   │ 拉取未读 / 新 UID
   ▼
收信线程 ── 解析 MIME ── 取 JSON 段 ── 校验信封
   │
   ▼
构造 b-t-f CoT（GeoChat 格式）
   │
   ▼
ChatMessageParser.getBundle()
   │
   ▼
广播 com.atakmap.android.chat.NEW_CHAT_MESSAGE
   │
   ▼
ATAK 内部：addMessageToConversation → 入库 → 会话刷新 → 通知 → CoT 落点


【发】ATAK 原生会话输入框
   │ 选联系人 → 选「邮件」
   ▼
PluginConnector 广播（ATAK 跳过默认网络投递）
   │
   ▼
插件：组 MIME（text/plain + application/json）→ 队列
   │
   ▼
SMTP 投递 → 回写状态
```

两条链路都不写 ATAK 数据库、不绘制任何聊天 UI。插件只在两端做"格式转换"。

---

## 3. ATAK 集成点

以下全部来自 `D:\ATAK\ATAK-CIV-5.6.0-SDK\main.jar` 的反编译核对，不是推测。

### 3.1 收信注入（核心路径）

| 类 | 成员 | 可见性 | 说明 |
|---|---|---|---|
| `com.atakmap.android.chat.ChatMessageParser` | `ChatMessageParser(MapView)` | public | 构造，需要 MapView |
| 同上 | `void parseCotEvent(CotEvent)` | public | 喂入一条 GeoChat CoT |
| 同上 | `Bundle getBundle() throws InvalidChatMessageException` | public | 转成 ATAK 聊天 Bundle |
| `com.atakmap.android.chat.ChatManagerMapComponent` | 内部字段 `newChatMessageReceiver` | private | 监听 `NEW_CHAT_MESSAGE` 广播 |
| 同上 | `addMessageToConversation(Bundle)` | private | 入库 + 刷新 + 通知 + 回调 |
| `com.atakmap.android.chat.ChatDatabase` | `addChat(Bundle)` | public | 直接写库，0.1 不用 |
| `com.atakmap.android.chat.ChatMessageListener` | `chatMessageReceived(Bundle)` | public 接口 | 通过 `ChatManagerMapComponent.addChatMessageListener` 注册 |

采用路径：`ChatMessageParser` → 广播 `com.atakmap.android.chat.NEW_CHAT_MESSAGE`。

这条路径的好处是，入库、会话列表刷新、未读角标、通知栏、地图落点全部由 ATAK 自己完成，插件不承担任何 UI 责任。

### 3.2 CoT 结构（b-t-f）

必须满足的字段：

| 位置 | 字段 | 要求 |
|---|---|---|
| event/@type | — | 必须是 `b-t-f` |
| event/@uid | — | 全局唯一，用 messageId |
| point/@lat, @lon | — | 不能是 0,0（会被当空点，落到几内亚湾） |
| point/@hae | — | 不能填 0（会被当海拔 0 米）；无值用 `9999999` |
| point/@ce, @le | — | 必须给合理值，否则地图误差圆异常 |
| detail/__chat/@chatroom | — | 决定会话归属 |
| detail/__chat/@senderCallsign | — | 会话里显示的名字 |
| detail/__chat/@messageId | — | 与 event/@uid 一致，用于去重 |
| detail/remarks | — | 正文文本 |
| detail/link/@uid, @type | — | 联系人关联，type 用 `a-f-G-U-C` |

参考结构（格式示意，非代码）：

```
<event version="2.0" uid="{messageId}" type="b-t-f" time="{ts}" start="{ts}" stale="{ts+24h}">
  <point lat="{lat}" lon="{lon}" hae="{hae}" ce="{ce}" le="{le}"/>
  <detail>
    <__chat parent="RootContactGroup" groupOwner="false"
            chatroom="{peerUid}" id="{peerUid}" senderCallsign="{callsign}"
            messageId="{messageId}">
      <chatgrp uid0="{senderUid}" uid1="{peerUid}" id="{peerUid}"/>
    </__chat>
    <link uid="{senderUid}" type="a-f-G-U-C" relation="p-p"/>
    <remarks source="{senderUid}" to="{peerUid}" time="{ts}">{body}</remarks>
  </detail>
</event>
```

### 3.3 发信接管

- 联系人的 `PluginConnector` 声明 action（暂定 `atak-email`）
- ATAK 收到发送动作后广播 `Intent(action)` + extra `MESSAGE`，并**跳过默认网络投递**
- 插件在 BroadcastReceiver 里收下，转交发信引擎
- 相关公开常量：`com.atakmap.android.chat.PLUGIN_SEND_MESSAGE_ALL_CHAT_ROOMS`、`PLUGIN_SEND_MESSAGE_EXTRA`

### 3.4 必须处理的原生入口冲突

ATAK 自带 `com.atakmap.android.contact.EmailConnector`：

| 项 | 值 |
|---|---|
| 构造 | `EmailConnector(String emailAddress)` |
| `getConnectionType()` | `connector.email` |
| `getConnectionLabel()` | `Email` |
| 实际行为 | 拼 `mailto:` + `EXTRA_EMAIL` 调起系统邮件 App |

后果：用户在联系人详情里点 Email，会跳出 ATAK 打开 Gmail / QQ 邮箱，而不是走插件。

0.1 的处理策略：联系人详情页用同名项覆盖原生项，优先级排在原生之上。覆盖优先级规则需要在实现阶段用真机验证，作为 0.1 的一个验收点。

### 3.5 不可逾越的约束

1. `ChatMessage` 类本身是包私有的，不能 new。只能走 `ChatMessageParser`，或按 14 个列名自己拼 Bundle。
2. `ChatDatabase$ChatDatabaseListener` 也是包私有的，实现不了。监听必须用 `ChatManagerMapComponent.addChatMessageListener(ChatMessageListener)`。
3. `addChat(Bundle)` 的键就是表列名，共 14 个：`id / conversationId / messageId / protocol / type / receiveTime / sentTime / readTime / senderUid / message / senderCallsign / status / rawCotEvent / cotEventUid`。
4. 会话刷新是异步的。注入广播后不能立刻去读会话内容做断言，要留延迟。

---

## 4. 数据格式

### 4.1 MIME 结构

```
multipart/alternative
├── text/plain        （人读，非 ATAK 收件人看到的就是这一段）
└── application/json  （机器读，ATAK 端优先解析）
```

为什么用 `alternative` 而不是 `mixed`：客户端会按优先级挑一段渲染，普通邮件客户端只会显示 text/plain，不会同时甩出两段原始 JSON。

已知风险：部分客户端对 `application/json` 处理不友好，可能显示为附件或乱码。缓解手段是把 JSON 段加 `Content-Disposition: inline`，并在 text/plain 末尾留一句提示。这一点在 0.2 的真机联调里验证。

### 4.2 JSON 信封

```json
{
  "v": 1,
  "id": "a1b2c3d4-...",
  "from": "a@example.com",
  "callsign": "N0CALL",
  "team": "Cyan",
  "to": ["b@example.com"],
  "type": "chat",
  "ts": 1764900000000,
  "body": "文字内容",
  "geo": {
    "lat": 34.746000,
    "lon": 113.625000,
    "hae": 112.4,
    "ce": 8.0,
    "le": 12.0,
    "src": "gnss",
    "ts": 1764899998000,
    "age": 0
  }
}
```

字段规则：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| v | int | 是 | 协议版本，当前 1 |
| id | string | 是 | UUID，去重主键 |
| from | string | 是 | 发件邮箱 |
| callsign | string | 是 | 显示名，取 ATAK 呼号 |
| team | string | 否 | 队伍色，用于会话着色，可空 |
| to | array | 是 | 收件人列表 |
| type | string | 是 | 固定 `chat`，为后续扩展（位置、状态）留位 |
| ts | long | 是 | 毫秒时间戳 |
| body | string | 是 | 正文，长度受 max_len 限制 |
| geo | object | 否 | 无 GPS 时为 null |
| geo.src | string | 是 | `gnss` / `last_known` |
| geo.age | int | 是 | 位置距发送时刻的秒数，0 表示实时 |

### 4.3 无 GPS 的三级降级

| 级别 | 条件 | 结果 |
|---|---|---|
| 1 | GNSS 新鲜，age < 60 秒 | `src=gnss`, `age=0`，正常落点 |
| 2 | 只有历史位置 | `src=last_known`, `age=N`，落点标注为历史 |
| 3 | 完全没有位置 | `geo=null`，正文不写坐标，不落点 |

级别 3 时不能编造坐标，也不能填 0,0。0,0 会被 ATAK 当成有效点画到几内亚湾。

### 4.4 text/plain 正文格式

```
[N0CALL] 我已到达预定位置，天气转差，准备下撤。

位置: 34.746000, 113.625000
地图: https://www.openstreetmap.org/?mlat=34.746000&mlon=113.625000#map=15/34.746000/113.625000

-- 由 ATAK 邮件插件 0.1 发送
```

- 首行 `[呼号]` 便于非 ATAK 收件人识别发信人
- 坐标行与地图链接受子开关控制
- 坐标用十进制度六位小数，约 0.1 米精度，足够且不冗余
- 链接用 OSM，因为 OSM 就是 WGS84，不产生偏移

---

## 5. 坐标处理

### 5.1 三个坐标系的关系

| 坐标系 | 来源 | 用途 |
|---|---|---|
| WGS84 | GPS 原始输出 | ATAK 内部、CoT、OSM |
| GCJ-02 | 国测局算法对 WGS84 加偏移 | 高德、腾讯 |
| BD-09 | GCJ-02 再偏移一次 | 百度 |

物理位置是唯一的，变的只是"同一张地图上画在哪"。ATAK 用 Android 原生 LocationManager，拿到的是干净 WGS84，不需要纠偏。

### 5.2 0.1 的决策：全程 WGS84，不做转换

- JSON 里：WGS84
- 正文里：WGS84
- 链接：OSM（WGS84）
- CoT point：WGS84

不引入 GCJ-02 转换的理由：转换要带境外判断和算法实现，一旦出错是 400–500 米级偏差，而且偏差是静默的，用户看不出来。相比之下，"对方自己按 OSM 看"是确定正确的。

如果对方用高德，2.x 再加一个「正文坐标用 GCJ-02」的选项，届时那个选项要明确标注"仅影响正文文字，不影响 JSON 与落点"。

### 5.3 地图落点

CoT 的 `point` 用 WGS84，ATAK 直接落点，插件不需要做任何地图侧处理。

---

## 6. 插件界面

### 6.1 布局

```
┌────────────────────────────────────┐
│  邮件插件 0.1.0                     │
├────────────────────────────────────┤
│  ┌──────────────────────────────┐  │
│  │  插件总开关             [ON] │  │
│  └──────────────────────────────┘  │
│                                    │
│  我的身份                           │
│   我的邮箱      [____________]     │
│   显示名        [____________]     │
│                                    │
│  服务器             [SMTP][IMAP]   │
│   服务器地址    [____________]     │
│   端口          [____]             │
│   加密          [SSL ▾]            │
│   授权码        [____________]     │
│   [ 测试连接 ]                      │
│                                    │
│  收信                               │
│   自动收信             [ON]        │
│   轮询间隔      [实时 ▾]           │
│   只收白名单           [OFF]       │
│                                    │
│  发信                               │
│   附带坐标             [ON]        │
│   正文显示坐标         [ON]        │
│   单封字数上限  [2000]             │
│                                    │
│  邮件地址簿                    [+] │
│   N0CALL   a@example.com      [>]  │
│   张三     c@example.com      [>]  │
└────────────────────────────────────┘
```

### 6.2 字段与默认值

| 设置项 | 键名 | 类型 | 默认 | 说明 |
|---|---|---|---|---|
| 总开关 | enabled | bool | false | 首次安装默认关 |
| 我的邮箱 | my_email | string | 空 | 权威来源 |
| 显示名 | my_name | string | 取 ATAK 呼号 | 可覆盖 |
| SMTP 地址 | smtp_host | string | 空 | |
| SMTP 端口 | smtp_port | int | 465 | |
| SMTP 加密 | smtp_security | enum | SSL | SSL / STARTTLS / 无 |
| IMAP 地址 | imap_host | string | 空 | |
| IMAP 端口 | imap_port | int | 993 | |
| IMAP 加密 | imap_security | enum | SSL | |
| 授权码 | auth_code | string | 空 | 加密存储 |
| 自动收信 | auto_receive | bool | true | |
| 轮询间隔 | poll_interval | int | 0 | 0=实时（短轮询） |
| 只收白名单 | whitelist_only | bool | false | |
| 附带坐标 | attach_geo | bool | true | 主开关 A |
| 正文显示坐标 | show_geo_in_body | bool | true | 子开关 B，依赖 A |
| 字数上限 | max_len | int | 2000 | |

### 6.3 服务器配置的协议选择

SMTP 与 IMAP 是两套独立配置，用分段按钮切换填写，不支持"一个地址通吃"。

原因：QQ、163 的收发域名不同（如 `smtp.qq.com` 与 `imap.qq.com`），合并成一个输入框必然出错。切换时保留各自已填内容，不互相覆盖。

### 6.4 连通性自检

「测试连接」按钮分别测两项，各自独立返回结果，超时 10 秒：

| 项 | 判定 |
|---|---|
| SMTP | 能完成 TLS 握手 + AUTH 登录 |
| IMAP | 能完成 TLS 握手 + LOGIN + 选中 INBOX |

先测 SMTP 再测 IMAP，任一失败就停并给出具体错误（拒绝连接 / 认证失败 / 超时 / 证书错误）。这一步把"服务器填错"和"授权码填错"区分开，是 0.1 最重要的可用性投入。

### 6.5 总开关语义

| 状态 | IMAP 收信 | 发信出口 | 联系人详情入口 | 通知 |
|---|---|---|---|---|
| 开 | 按轮询运行 | 挂载 | 显示「邮件」 | 正常 |
| 关 | 停止，取消定时器 | **注销** | 隐藏 | 不产生 |

关键约束：关闭时必须**注销 PluginConnector**，不能只在回调里判断开关后 return。

原因：ATAK 一旦把消息投给 PluginConnector 就跳过默认网络投递。如果插件收下却不处理，用户看到消息进了会话、显示已发出，实际什么都没发生。这是最隐蔽的失效模式，必须从结构上避免。

总开关关闭时，已入库的历史消息保留，未发出的队列暂停。

---

## 7. 地址簿与联系人

### 7.1 存储模型

插件自己的 SharedPreferences，存 JSON：

```
{
  "contacts": [
    { "uid": "ANDROID-3524...", "email": "a@example.com", "callsign": "N0CALL", "source": "atak" },
    { "uid": "mail:9f86d081...", "email": "c@example.com", "callsign": "张三", "source": "manual" }
  ]
}
```

- `source=atak`：从 ATAK 联系人里挑的，uid 是 ATAK 原始 uid
- `source=manual`：纯邮件联系人，uid 用 `mail:` + 邮箱哈希，用于在会话里造一个非 TAK 联系人

### 7.2 为什么不用 contact 的 email 字段

SDK 里的实际情况：

- contact 的 email 是 CoT 属性 `emailAddress`
- 只有读的路径（`CotMapComponent` 的 `emailViewReceiver` 读到后 `new EmailConnector(...)`）
- 没有写入口
- 若联系人是 TAK Server 同步下来的，每次 CoT 更新都会覆盖

所以插件不碰这个字段，自己维护映射表。

### 7.3 两处编辑入口

**入口一：插件设置页 → 邮件地址簿**

- 右上 `[+]` 弹出选择：从 ATAK 联系人挑选 / 手动输入邮箱
- 列表项点开可改邮箱、可删除
- 显示格式：`呼号 邮箱`

**入口二：联系人详情页 → 「设置邮件地址」**

- 在联系人详情菜单里加一项
- 点开直接弹输入框，预填已有值
- 保存即落到同一张表

这样用户在对的地方面前做事，不用先跳到插件页再找回来。

### 7.4 收信时的身份映射

收到邮件，拿 `from` 地址查表：

| 情况 | 处理 |
|---|---|
| 命中 `source=atak` | senderUid 用该联系人的 ATAK uid，会话归到已有联系人 |
| 命中 `source=manual` | senderUid 用 `mail:` + hash，会话里显示为独立联系人 |
| 未命中 | 自动建一条 `source=manual`，callsign 取 JSON 里的 callsign，缺失则取邮箱前缀 |

---

## 8. 收信引擎

### 8.1 协议

IMAP4 over SSL，默认 993 端口。0.1 建议直接用 JavaMail，理由是它在 MIME 解析、字符集、quoted-printable 软换行这些坑上已经踩过一遍，自己写性价比太低。

### 8.2 "实时"的真实成本

这里要说明白：**JavaMail 不支持 IMAP IDLE 长连接推送**。

所以"实时"在 0.1 的实现是短轮询，间隔 10–15 秒。用户在 15 秒内看到消息，体感接近即时，但不是服务器推送。

真 IDLE 要自己实现 IMAP 协议层或引入第三方库，属于 0.2 之后可以考虑的优化，0.1 不做。

轮询间隔选项：

| 选项 | 实际行为 |
|---|---|
| 实时（默认） | 12 秒轮询一次 |
| 30 秒 / 1 分钟 / 5 分钟 / 15 分钟 | 按值轮询 |
| 手动 | 只在用户点「立即收信」时拉取 |

### 8.3 增量拉取

- 记录每个账号最近一次成功拉取的 UIDVALIDITY + 最大 UID
- 只拉 UID 大于记录值的邮件
- 不依赖 `\Seen` 标记（避免和用户其他客户端互相干扰）

### 8.4 去重

三层：

1. 服务端 UID 递增，不重复拉
2. JSON 里的 `id` 与本地最近 500 条比对
3. CoT 的 messageId 与 ATAK 会话已有消息比对（`ChatMessageListener` 缓存）

### 8.5 解析容错

| 情况 | 处理 |
|---|---|
| 没有 JSON 段 | 按纯文本消息处理，正文取 text/plain |
| JSON 解析失败（软换行截断） | 同上降级，正文取 text/plain |
| `v` 字段大于当前支持版本 | 降级为纯文本，不报错 |
| `type` 不是 chat | 忽略，留给后续版本 |
| 发件人不在白名单且开了白名单 | 丢弃，不落会话 |

降级为纯文本时，仍然构造 CoT 注入会话，只是不带 geo，正文原样进 remarks。

---

## 9. 发信引擎

### 9.1 触发路径

```
会话输入框输入文字
  → 选联系人 → 选「邮件」
  → ATAK 广播 Intent(action) + extra MESSAGE
  → 插件 BroadcastReceiver
  → 组 MIME → 入队
```

### 9.2 队列与状态机

```
pending ──▶ sending ──▶ sent
              │
              └──▶ failed ──▶ (退避重试) ──▶ pending
                        │
                        └──▶ giveup
```

- 队列持久化，杀进程不丢
- 状态回写到会话消息的 status（发送中 / 已发送 / 发送失败）

### 9.3 重试策略

| 次数 | 间隔 |
|---|---|
| 1 | 30 秒 |
| 2 | 2 分钟 |
| 3 | 10 分钟 |
| 之后 | 标记 giveup，会话里显示"发送失败，点击重试" |

区分可重试错误（网络超时、连接拒绝）与不可重试错误（认证失败、收件人不存在）。不可重试的直接 giveup，不浪费三次机会。

### 9.4 长度限制

正文超过 `max_len` 时拒绝发送并提示，不静默截断。静默截断会让人以为话传到了。

---

## 10. 异常与用户可见性

| 场景 | 插件行为 | 用户看到 |
|---|---|---|
| 总开关关 | 不注册任何东西 | 联系人里没有「邮件」项 |
| 未配置邮箱 | 拒绝发送 | 提示"请先在插件设置里填写邮箱" |
| 授权码错误 | 测试连接失败 | 明确显示"认证失败"，不是笼统的"连接失败" |
| 断网 | 消息入队 | 会话显示"等待发送" |
| 发送失败 3 次 | giveup | 会话显示"发送失败，点击重试" |
| 收信时对方无坐标 | geo=null | 会话有气泡，地图无落点 |
| 收到非本插件邮件 | 按纯文本处理 | 正常出现气泡，无坐标 |

原则：任何失败都必须在会话里看得见，不能只在设置页的日志里。

---

## 11. 安全与隐私

### 11.1 凭据

授权码用 Android Keystore 加密后存 SharedPreferences，明文不落盘。

### 11.2 传输

SMTP 与 IMAP 都强制 TLS，不给"无加密"作为默认选项（可以选，但要红字警告）。

### 11.3 邮件本身不是端到端加密

要明确告知用户：邮件在服务器上是明文可读的。插件做的 TLS 只保护"设备到服务器"这一段。真正的端到端要 PGP，0.x 不做。

### 11.4 坐标外泄

坐标是敏感信息。`attach_geo` 默认开（这是核心功能），但首次启用时弹一次说明："开启后，你的位置会随邮件离开设备，并留存在邮件服务器上。"

### 11.5 身份不可信

邮箱地址是自由文本，不能当身份凭证。别人可以伪造 From。SPF/DKIM 只能防"冒充某个域名"，防不了"用自己域名冒充别人名字"。插件不做身份认证，只在界面上如实显示发件邮箱，不显示"已验证"。

---

## 12. 权限与清单

| 权限 | 用途 |
|---|---|
| INTERNET | 收发邮件 |
| ACCESS_NETWORK_STATE | 判断网络可用性，避免无网空转 |
| ACCESS_FINE_LOCATION | 读当前坐标 |
| FOREGROUND_SERVICE + FOREGROUND_SERVICE_DATA_SYNC | 常驻收信（Android 14+ 需要声明类型） |
| POST_NOTIFICATIONS | Android 13+ 通知权限 |
| RECEIVE_BOOT_COMPLETED | 可选，开机后按总开关状态恢复 |

不申请：存储、相机、通讯录、短信。

---

## 13. 版本切分与验收

### 0.1 设置骨架

范围：设置页 + 总开关 + 地址簿 + 连通性自检。

验收：

1. 安装后总开关默认关闭，联系人详情里看不到「邮件」项
2. 填写邮箱、SMTP、IMAP、授权码后，点「测试连接」，两项都返回明确结果
3. 故意填错授权码，提示"认证失败"而不是"连接失败"
4. 地址簿能增、改、删，重启 ATAK 后仍在
5. 联系人详情页的「设置邮件地址」能写入并回显
6. 总开关打开后，联系人详情里出现「邮件」项；关闭后消失（不是变灰）

第 6 条是这一版最关键的一条，验证的是 connector 的动态挂载/注销，不是 UI 显隐。

### 0.2 收发文字

范围：收发纯文字，进原生会话，不带坐标。

验收：

1. A 发一条，B 的 ATAK 会话在 15 秒内出现气泡
2. 呼号、正文、时间正确
3. B 回复，A 能收到
4. 发送时断网，消息显示"等待发送"，恢复网络后自动补发
5. 用普通邮件客户端（Gmail）给插件邮箱发一封纯文本，ATAK 会话里能看到
6. 插件发的邮件，在 Gmail 里打开是正常可读的中文，不是乱码

### 0.3 坐标

范围：主开关 + 子开关 + 地图落点。

验收：

1. 开主开关发送，B 的地图上出现标记，位置误差在 GPS 精度内
2. 关主开关发送，B 只有气泡没有标记
3. 主开关开、子开关关，B 有标记，正文里没有坐标行
4. 主开关关时子开关置灰不可点
5. ATAK 无 GNSS 时，消息能发出，但会话标注"位置未知"
6. 用 Gmail 打开带坐标的邮件，能看到可点击的地图链接，点开落在正确位置

---

## 14. 待定项

| 项 | 说明 | 何时定 |
|---|---|---|
| JavaMail 版本 | 需要和 ATAK 的 minSdk / Android 版本兼容，5.6.0 的 targetSdk 待确认 | 开工前 |
| connector 覆盖优先级 | 同名项能否稳定压过原生 EmailConnector，需真机验证 | 0.1 验收 |
| 前台服务类型 | Android 14 的 dataSync 类型有时长限制，长跑可能被系统杀 | 0.1 实现时 |
| 单账号还是多账号 | 0.1 只做单账号，多账号留到 0.4 | 已定 |
| 会话分组方式 | 一个联系人对一个会话，还是所有邮件合成一个会话 | 0.2 前 |