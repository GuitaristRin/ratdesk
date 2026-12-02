# RatDesk 线路协议 v2（PROTO_VER = 2）

> **地位**：本文件是 RatDesk 线路协议的正典。各端（`pc/ratdesk.py`、`android/`、Rust 重写）
> **不共享实现，共享本 spec**；改协议先改这里，再改各端。
>
> **来源**：2026-12-02 从 `pc/ratdesk.py` v1.15 与 `android/protocol/` v0.5 逆向整理。
> 每条后面的 `py:NNNN` 是 `pc/ratdesk.py` 的行号（v1.15，提交 `c76e614`），用来对照；
> 代码与本文冲突时先记差异、再决定修哪一边，不默认代码正确。
> 标 **〔未定〕** 的是现实现里的行为，但还没确认它是有意的契约。

---

## 1 · 传输层

| 项 | 值 |
|---|---|
| 被控端监听端口 | TCP `47777`（`DEFAULT_PORT`，py:63） |
| 中继端口 | TCP `47780`（`DEFAULT_RELAY_PORT`，py:1353） |
| 加密 | 所有被控端连接都是 TLS；被控端用自签名证书 |
| 证书校验 | 控制端不走 CA 校验，用 **TOFU 指纹固定**（§1.1） |
| TCP 选项 | 双方 `TCP_NODELAY`；收发缓冲各 4 MiB（py:1400，Kotlin `RatClient`） |

### 1.1 证书指纹与目标机 ID

- 指纹 = `sha256(证书 DER)` 的小写 hex（Kotlin `Crypto.sha256Hex(cert.encoded)`）。
- 目标机 ID = `upper(sha256_hex("ratdesk-id:" + 指纹)[:6])`（py:1527）。中继寻址用它。
- 证书和私钥保存在 `~/.ratdesk/`（py:73、py:382）。**换证书 = 指纹和 ID 都会变**，已固定该指纹的
  控制端会报警告。所以重写必须**原样读取已有证书文件**，不能重新生成。
- 同一会话的数据连接，指纹必须和控制连接一致，否则拒绝（Kotlin `openDataConn`）。

---

## 2 · 消息帧

所有 JSON 消息和桌面二进制包都用同一种帧（py:404–428）：

```
u32 BE  length
bytes   payload[length]
```

- JSON 负载是 UTF-8，`ensure_ascii=False`（可以直接含中文）。
- `length == 0` 解码成空对象 `{}`。
- 单条上限：PC 端 `MSG_MAX = 64 MiB`（py:65），Kotlin 是 512 MiB。
  **〔未定〕** 两端上限不一样。按 spec，接收方至少要接受 64 MiB。
- **兼容规则**：未知字段一律忽略；缺字段按默认值处理（Kotlin `ignoreUnknownKeys = true`）。

数据连接上除了帧，还有**裸字节流**（文件段、测速），见 §5。

---

## 3 · 连接类型分流

被控端读每条新 TLS 连接的**第一条消息**（py:1128）：

- 含 `"op"` 键 → **控制连接**，第一条必须是 `auth1`（§4）。
- 不含 `"op"` → **数据连接**，第一条是 `{"token": <hex>, "mode": <str>?, ...}`（§5）。

---

## 4 · 控制连接

### 4.1 认证握手（py:1133–1172；Kotlin `RatClient.auth`）

```
C → S  {"op":"auth1", "nc":hex(16B 随机), "ver":2, "app":<客户端版本串>}
S → C  {"ok":true, "salt":hex(16B 随机), "ver":2}
       | {"ok":false, "error":...}          // 被锁定 / 版本不一致
C → S  {"op":"auth2", "proof":hex(HMAC(key, "ratdesk-c" ‖ nc ‖ salt))}
S → C  {"ok":true, "proof":hex(HMAC(key, "ratdesk-s" ‖ salt ‖ nc)),
        "host":str, "user":str, "cwd":str, "ver":2, "app":<被控端版本串>}
       | {"ok":false, "error":"密码错误"}
```

- `key = PBKDF2-HMAC-SHA256(utf8(password), salt, 200000 次, 32 字节)`。
- `HMAC` 即 HMAC-SHA256；`‖` 表示字节拼接；`"ratdesk-c"`/`"ratdesk-s"` 是 ASCII 字面量。
- 被控端用常数时间比较 `proof`；验证失败先延迟 0.6 s 再回应（py:1159）。
- 控制端**必须**校验服务端 `proof`，不一致就断开（双向认证）。
- 两端 `ver` 不一致：被控端拒绝并说明原因；控制端也必须拒绝。
- **失败锁定**：同一来源 IP 连续失败 8 次，锁定 30 s（py:566–581）。
  **〔未定〕** 经中继进来的连接，peer 一律记作 `"relay"`（py:1758），所以所有中继用户共用同一个锁定计数。

### 4.2 超时

| 阶段 | 超时 |
|---|---|
| 握手阶段（服务端） | 30 s |
| 认证后控制连接 | 1800 s |
| 数据连接（文件） | 600 s |
| 桌面 stream 发送 | 20 s（发不出去就当对端失联，回收会话） |
| 桌面 input | 1800 s |

### 4.3 请求 / 响应

认证之后严格**一问一答**：`C → S {"op":<名>, ...参数}`，`S → C {"ok":bool, ...}`。
失败统一是 `{"ok":false, "error":<人类可读>}`。

- `op` 不区分大小写（服务端先转小写，py:1176）。
- 重复的 `auth1`/`auth2` 直接忽略、不回应（py:1177）。**〔未定〕**
- 未知 op → `{"ok":false,"error":"未知操作: <op>"}`。
- `bye` → `{"ok":true}`，然后服务端关闭连接。

### 4.4 操作表（`ServerOps`，py:667–978）

路径参数都由服务端按会话 `cwd` 解析；设了 `--root` 时，解析结果必须落在 root 内，
否则返回权限错误（py:483–500）。

| op | 参数 | 成功响应字段 | 门控 |
|---|---|---|---|
| `ls` | `path?`（默认 `.`） | `entries[{n,d,s,m}]`（最多 5000 条，目录在前、按名字不分大小写排序），`cwd` | |
| `cd` | `path` | `cwd` | |
| `pwd` | — | `cwd` | |
| `stat` | `path` | `isdir, size, mtime` | |
| `mkdir` | `path` | — | RO |
| `mkdirs` | `path, dirs[]`（相对路径） | — | RO |
| `del` | `path` | — | RO |
| `put_file` | `path, size, nstreams?` | `token, ranges[[off,len]], done[[off,len]], resume, cwd` | RO |
| `put_end` | `path, size` | `size`（实际大小，不存在时为 -1）, `expect` | |
| `put_batch` | `path`（目标目录） | `token` | RO |
| `put_batch_end` | `token` | `files, bytes, done[rel]` | |
| `get_begin` | `path, only?[rel]` | 文件：`kind:"file", base, size`；目录：`kind:"batch", base, token, dirs[], batch[{rel,size}], big[{rel,size}], total` | |
| `get_file` | `path, nstreams?` | `size, token, ranges` | |
| `exec` | `cmd, timeout?`（默认 3600，最大 86400） | `code, elapsed, out, err`（各截断到 8 MiB） | NX |
| `screen` | — | `png`（base64） | NX |
| `msg` | `text` | — | NX |
| `clip_get` | — | `text` | NX |
| `clip_set` | `text` | — | NX |
| `desktop_begin` | `quality?, view_w?` | `token, quality, monitors[{x,y,w,h,primary?}], max_scale` | NX |
| `info` | — | `host, user, platform, cpu, cwd, caps, disk_total?, disk_free?, mem_total?, mem_free?` | |
| `speed_begin` | `mb?`（默认 256，最大 8192）, `dir:"down"\|"up"` | `token, size` | |

门控：`NX` = 被控端 `--no-exec` 时拒绝；`RO` = `--read-only` 时拒绝（py:1184–1193）。
`put_end` 和 `put_batch_end` 不受 RO 拦截，但它们只做收尾。

字段说明：
- `entries` 项：`n` 名字，`d` 是否目录，`s` 字节数（目录为 0），`m` 修改时间（Unix 秒，整数）。
- `get_begin` 目录模式：< 8 MiB 的文件进 `batch`（打包走一条批量流），其余进 `big`（逐个 `get_file`）。
  跳过以 `.` 开头的子目录。`batch` 超过 20000 条直接报错。传 `only` 时只保留 `batch` 里的这些 rel，`big` 置空。
- `info.caps`（py:650）：`{platform:"win"|"x11"|"cli", desktop, screen, exec, clip, msg}`，均为 bool。
  **没有 `caps` 的旧被控端，控制端按「全能力 Windows」处理。**
- `info.python` 是 Python 端特有字段，其他实现可以不发。

### 4.5 分段规则（py:431–454）

- `split_ranges(size, k)`：`k' = clamp(k, 1, ceil(size / 8 MiB))`，按 `ceil(size / k')` 等分，
  返回 `[[off, len], ...]`。`size <= 0` 返回 `[[0, 0]]`。
- `auto_streams(size)`（控制端选 `nstreams` 时用）：≥256 MiB → 6，≥64 MiB → 4，≥8 MiB → 2，否则 1。

### 4.6 断点续传（py:734–783）

- 被控端在目标文件旁边写 `<path>.lpart` sidecar：`{"size":N, "nstreams":k, "done":[[off,len],...]}`。
- `put_file` 时，sidecar 存在、`size` 相同且目标文件存在 → `resume:true`，用 sidecar 里的 `nstreams` 重新分段，
  并回传 `done`。控制端只需要补传不在 `done` 里的段。
- 否则清空目标文件、删除 sidecar，从头开始。
- `put_end` 时实际大小等于 `size` → 删除 sidecar。
- **sidecar 的文件名和格式就是持久化契约**，Python 和 Rust 被控端必须能互相续传。

---

## 5 · 数据连接

第一条消息：`{"token":<hex64>, "mode"?, "offset"?, "length"?, "idx"?, "k"?}`。

- 令牌 = 32 字节随机数的 hex。TTL 120 s，**每次使用都续期**（py:518–541）；
  因此同一个令牌可以开多条数据连接。
- 令牌无效或过期 → 服务端直接关闭连接，不回应。
- 处理完毕后服务端关闭连接。

| 令牌 mode | 首条消息额外字段 | 之后的线路内容 |
|---|---|---|
| `put` | `offset, length` | C→S 裸字节 `length` 个，写到文件 `offset` 处；无回应 |
| `get` | `offset, length` | S→C 裸字节 `length` 个 |
| `batch_put` | — | C→S 重复 `{u32 BE 名长 n; utf8 rel[n]; u64 BE size; 字节[size]}`，`n == 0` 结束；S→C `{"ok":true,"files","bytes"}` |
| `batch_get` | `idx, k` | S→C 发送 `batch[idx::k]` 中的文件，格式同上，最后 `u32 0` 结束；然后 S→C `{"ok":true}` |
| `speed` | — | `down`：S→C 发 `size` 个裸字节；`up`：C→S 发 `size` 个；之后 S→C `{"ok":true,"bytes","elapsed"}` |
| `desktop` | `mode:"desktop_stream"\|"desktop_input"` | §6 |

- `batch_put` 的 rel：`\` 转成 `/`，去掉首尾 `/`；任何一段为空、等于 `..` 或含 `:` 都拒绝（py:503）。
  名长上限 4096。
- 多条 `batch_get` 连接用 `idx = 0..k-1` 把文件列表分成 k 份并行拉取（按下标取模，不是按大小均衡）。
  **〔未定〕** 控制端怎么选 `k`、`batch` 怎么分组（`_balance_groups`，py:457），还要回头核对 `Cli` 的实现。

---

## 6 · 远程桌面

`desktop_begin` 拿到令牌后，控制端用同一个令牌开**两条**数据连接：

- `{"token":T, "mode":"desktop_stream"}`：S→C 画面与通知。
- `{"token":T, "mode":"desktop_input"}`：C→S 键鼠与控制。

同一被控端最多同时 3 条 stream（py:550），超出时先发 `stream_end` 再关闭。
**〔未定〕** v1.15 的提交说明写了「并发会话共享抓屏」，这里还要对照最新实现确认。

### 6.1 `desktop_begin` 参数

- `quality`：`auto | fluent | hd | eco`，非法值按 `auto` 处理。
- `view_w`：控制端视口宽度（像素）。若 `主屏宽 > view_w × 1.4`，
  则 `max_scale = min(4, ceil(主屏宽 / view_w))`，否则 1（py:891–905）。

画质档（py:1920）：

| 档 | 缩放 | 帧率上限 | zlib 级别 |
|---|---|---|---|
| `auto` | 自适应，下限 `max_scale` | 30 | 1 |
| `fluent` | 2 | 30 | 1 |
| `hd` | 1 | 30 | 1 |
| `eco` | 2 | 10 | 6 |

缩放和帧率调度属于被控端内部策略，**不是线路契约**；线路上只有帧头里的 `scale` 字段。

### 6.2 stream 连接（S→C）

每条消息都用 §2 的帧，按负载**首字节**区分：

- `'{'`（0x7B）→ JSON 通知：

  | op | 字段 | 含义 |
  |---|---|---|
  | `cursor` | `shape` | 远端光标形状变了（`arrow ibeam wait cross uparrow sizenwse sizenesw sizewe sizens sizeall no hand appstarting help`；未知形状一律按 `arrow`） |
  | `clip` | `text` | 远端剪贴板变了（只在 `clipsync` 打开且非只读时发） |
  | `paused` | `reason`（`locked`\|`no-surface`\|…）, `msg` | 画面暂时抓不到；期间约每 20 s 重发一次，兼作心跳 |
  | `resumed` | — | 画面恢复，紧接着发全帧 |
  | `stream_end` | `msg` | 流异常结束，附原因 |

- `0x02` → **帧头**（大端，py:3369）：

  ```
  u8  0x02
  u16 sw, sh            帧空间宽高（物理尺寸 / scale）
  u8  flags             bit0 = 全帧
  u8  scale             1..4
  u16 nrect
  nrect × { u16 x, u16 y, u16 w, u16 h }   帧空间坐标
  u32 nchunk
  u32 raw_total         所有矩形像素的总字节数
  ```

  帧头后面**紧跟** `nchunk` 条数据消息（每条都是独立的 §2 帧）：

  ```
  u32 comp_len
  u32 raw_len
  bytes data[comp_len]   comp_len == raw_len 表示未压缩；否则是独立的 zlib 流
  ```

  把所有块解压后按顺序拼起来，长度等于 `raw_total`；内容是各矩形**依次**按行主序紧凑排列的
  **BGRX**（每像素 4 字节，B、G、R、填充）像素。控制端维护一块 `sw×sh` 的缓冲，按矩形写回。
  `sw/sh` 变化或 `flags.bit0` 置位时，控制端应当先重建缓冲。
  被控端分块大小是 128 KiB，压缩收益不到 10% 就发原始数据，这些都是**发送方策略**，接收方不能依赖。

### 6.3 input 连接（C→S）

都是 JSON，除 `bye` 外**没有回应**。

| op | 字段 | 语义 |
|---|---|---|
| `mm` | `x, y` | 鼠标绝对移动，**帧空间**坐标；服务端乘当前 scale、加显示器偏移，并夹在当前屏内 |
| `md` / `mu` | `btn` | 按下 / 抬起：1 左 2 右 3 中 4 X1 5 X2 |
| `wh` / `whh` | `d` | 垂直滚动（>0 向上）/ 水平滚动（>0 向右），单位为「格」（Windows 一格 = 120） |
| `kd` / `ku` | `vk` | 按下 / 抬起，**Windows 虚拟键码**（1..254）；Linux 被控端负责转换 |
| `release` | — | 松开所有已按下的键和鼠标键（控制端失焦时发） |
| `quality` | `q` | 切换画质档 |
| `resync` | — | 请求全帧 |
| `mon` | `i` | 切换显示器（`monitors` 的下标），随后发全帧 |
| `clipsync` | `on`（默认 true） | 开关剪贴板双向同步 |
| `clip` | `text` | 写被控端剪贴板（只读时忽略） |
| `view` | `ro` | 只读查看模式：为 true 时忽略所有注入 |
| `bye` | — | 回 `{"ok":true}` 后关闭 |

- 画面处于 `paused` 时，丢弃 `mm md mu wh whh kd ku`（避免盲操作）。
- 每次注入后唤醒画面流，让它立刻追一帧。

---

## 7 · 中继（py:1431–1758）

中继只转发 TCP 字节，**TLS 是控制端和被控端端到端建立的**，中继看不到内容。
握手用**一行 JSON + `\n`**（明文，单行上限 64 KiB），之后是裸字节桥接。

中继认证：`auth = hex(HMAC-SHA256(utf8(中继密码), utf8(role + "|" + session + "|" + id)))`。
中继没设密码时，`auth` 为空串，任何人都能用（需显式 `--insecure-relay`）。

| role | 发起方 | 请求字段 | 中继行为 |
|---|---|---|---|
| `target` | 被控端，长连接 | `id`（目标机 ID）, `auth`（session 为空） | 注册 ID；ID 已在线 → `{"ok":false,"error":"id already online"}`。**成功时不回应**，之后中继通过这条连接下发 `{"op":"dial","session":S}\n` |
| `client` | 控制端，每条连接一个 | `id`, `session`（8 字节随机 hex）, `auth` | 目标不在线 → `{"ok":false,"error":"target offline"}`；否则回 `{"ok":true}`，暂存 15 s，并通知 target 来 dial |
| `dial` | 被控端，收到通知后 | `session`, `auth`（id 为空） | 和暂存的 client 桥接；session 不存在就关闭 |
| `ping` | 任意，探测在线 | `id`, `auth`（session 为空） | 回 `{"ok":true,"online":bool}` 后关闭 |

- `dial` 之后，被控端在这条连接上**作为 TLS 服务端**握手，再按 §3 正常处理。
- 控制端的**每一条**连接（控制连接和每条数据连接）都单独走一次 `client` 握手。
- target 断线后每 10 s 重连一次。

---

## 8 · 本地持久化（客户端 / 被控端各自所有，不上线路）

列在这里，是因为重写后要能**无缝接管**老用户的数据目录 `~/.ratdesk/`：

| 文件 | 所有者 | 说明 |
|---|---|---|
| `server_cert.pem` + `server_key.pem` | 被控端 | 自签名证书。已有文件**必须原样复用**（常见为 RSA-2048 + PKCS#1 `RSA PRIVATE KEY`，py:362–365、py:384）；Rust 新生成用 ECDSA P-256 + PKCS#8 `PRIVATE KEY`（参 `DECISIONS` D6）。决定指纹和目标机 ID（§1.1） |
| `known_hosts.json` | 控制端 | TOFU 指纹记录（py:74、py:1369） |
| `hosts.json` | GUI 控制端 | 主机簿；Windows 上密码用 DPAPI 加密（py:5188、py:6032） |
| `menu.json` | CLI 菜单 | 上次的参数 |
| `<目标>.lpart` | 被控端 | 断点续传 sidecar（§4.6） |

**〔未定〕** 各文件的字段格式还没逐个整理，接管前要补齐。

---

## 9 · 待核对清单

- [ ] 控制端 `get` 和批量上传怎么选 `nstreams`、`k`（`Cli`，py:3894 起）。
- [ ] v1.15 「并发会话共享抓屏」之后的 stream 上限语义。
- [ ] `~/.ratdesk/` 下各 JSON 的字段格式。
- [ ] Linux 被控端的 VK → keysym 映射表（Windows VK 是线路契约，映射表是 X11 实现细节）。
