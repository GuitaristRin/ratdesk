# Agent 笔记：Vue 管理界面与原生主机簿/会话的边界

状态：已实现

## 先说结论

Vue 是新桌面管理界面的唯一 UI；真实桌面模式通过本地标准输入输出（stdio）访问原有 hosts.json 主机簿，普通离线 HTML 仍使用独立 mock。用户明确否决打开旧 Tkinter GUI 的过渡方案，故不保留旧 GUI IPC。宿主 IPC 包括设备簿 CRUD、本机共享的 status/start/stop 和固定仓库链接；控制端会话未迁移前禁用对应按钮。新前端不自动探测、启动被控服务或新增控制协议。

## 问题

原 Tkinter 的 App 同时负责设备清单/表单、主机簿、认证、会话、画面和文件窗口。直接把全部远程逻辑搬入 WebView 会扩大权限范围，破坏原来的认证与跨端协议边界；只保留 mock 又无法进行真实本地管理。

## 决策

- `frontend/src/useDeviceBook.ts` 管理 UI 快照、选择、筛选与错误；`frontend/src/components/` 按设备页、编辑器、本机共享和设置拆分。
- `frontend/src/desktopAdapter.ts` 选择桌面适配层，使用 revision（主机簿文件版本标记）进行写入前校验。线上状态未探测时为 null（未知），不伪造在线或已连接。
- `pc/ratdesk.py` 的 hostbook_request 提供本地列表/添加/编辑/删除。响应仅投影元数据，不回传 password、原中继密钥或未知扩展字段；目标变化清除旧密码，同目标重命名保留原凭据。共享 HostStore 原子写入，严格读取失败不覆盖损坏文件；原生 GUI 持有单实例锁时拒绝桌面写入。
- `frontend/native/` 是实际 Windows WinForms/WebView2 原生应用宿主，使用同一 Vue 构建资源和本地 stdio，交付为 RatDesk.exe；固定虚拟本地资源 origin，禁止外部导航和通用宿主调用，不监听 HTTP。此前未成功构建的 Tauri 原型已本地归档，不进入正式交付；只保留一个已验证的 Windows 宿主。浏览器只用于隔离测试，不是交付入口。
- 原生与 mock 使用同一状态区域、DockToggle 圆形弹簧插拔按钮、设备列表和仅在线开关。原生按用户要求默认深色，窗体、WebView、DWM 标题栏共同采用 Dusk 的背景 #111113，DWM 属性在创建和激活时重应用，取消独立边框色；真实设备状态未知时不伪造在线，刷新仅为次级图标。任何已确认的视觉布局变更应另行确认。设备选择延用 Dusk 导航高亮过渡，表单延用 delay-reveal 动画，语言偏好在本机 WebView UI 设置持久化。
- Windows 宿主移除旧 gui 启动命令及 IPC，Python 单独运行的历史入口保留兼容，不能成为新前端的回退入口。使用 sessionAvailable 与 shareAvailable 独立标记控制端会话、被控端共享能力；WinForms 宿主共享为真实能力，mock 支持独立连接/断开与共享启停。

- 本机共享使用 ShareBridge 持有的独立 Python ui-share 子进程，复用 serve() 与原 TLS 认证，监听成功再发送 ready。只有用户点击启动之后创建进程；端口检查、随机临时密码经 stdin 首行传递而非命令行，关闭 stdin 触发 stop_event 并结束子进程，窗口退出同样停止，不停止外部实例。实际启动与认证材料不写入 WebView 存储；运行中的临时共享密码仅用于本地 UI 显示，停止即清除。默认不监听，不启用中继、UPnP 或更改防火墙。
- 本机 IP 仅对 Python 服务通告的地址做展示排序：Windows GetIfEntry2 的硬件标志、活动状态、IPv4 网关优先显示实际联网物理网卡；保留虚拟或未知的候选地址按网卡名折叠查看，每个地址都可复制。不硬编码任一用户 IP，不读取网络凭据、不探测其他设备、不改路由。共享页复用 Dusk DockToggle 圆形弹簧按钮；CopyButton 在剪贴板写入成功后才动画显示对勾与已复制，失败为错误提示。隐藏密码立即替换旧输入，只有新掩码内容进入动画，避免明文淡出残留。
- 关于页只允许打开固定的 https://github.com/flyingsprialrat/ratdesk，通过系统默认浏览器而不是放开 WebView 外部导航。

### 正确做法

- 将实际主机簿 CRUD 放到 Python hostbook_request，通过适配层调用。
- 自动化测试为 Python 进程设置临时 HOME/USERPROFILE，使用虚构主机簿。
- 新窗口获得焦点或手动刷新后更新列表；保留对独立历史 GUI 的主机簿互斥保护。

### 不要这样做

- 不在 WebView 建 socket、执行系统/远端命令、暴露通用进程 API 或读取完整 hosts.json；禁止跳转至旧 GUI。
- 不把中继地址的密码字段或旧 DPAPI 内容发送给前端。
- 不因为原生窗口锁被占用而让并发写入覆盖文件。

## 考虑过的备选方案

### 让浏览器直接读取 hosts.json

实现简单，但会暴露宿主文件和凭据、不能可靠复用旧版并发边界。

### 同时重写远程会话/渲染/协议

能够实现彻底独立的新会话窗口，但不是本轮管理界面拆分的范围，会同时改变安全敏感核心和跨端兼容面。

## 后果

- 收益：真实、持久化的主机簿管理与离线 mock 均可运行，原始 RatDesk 核心与认证保留。
- 代价：状态不自动探测，真实客户端远程操作需要后续安全会话层接入，暂不可用；当前正式桌面宿主仅为 Windows。
- 重新评估条件：另行设计并验证原生会话生命周期和安全权限后，再迁移实际会话管理界面。

## 验证

- `python -m py_compile pc/ratdesk.py`
- `python -B -m unittest discover -s pc/tests -p "test_ui_*.py" -v`
- 在 frontend 执行 `npm run build`、`npm test`、`npm run test:ui` 和 `npm run test:desktop`。
- `npm run desktop:build` 构建真实 Windows 原生应用；使用发布目录 RatDesk.exe 的 --self-test 实际打开原生窗口并验证隔离主机簿、旧 IPC 拒绝、固定仓库链接和临时 HOME 下真实回环共享启停。原生自测同时验证网卡排序（合成物理、虚拟、断开及回环地址）、本机 IP UI；真实机器的硬件标志只在本地读取，不写入版本库。

## 适用范围

- `pc/ratdesk.py`
- `pc/tests/test_ui_hostbook.py`
- `frontend/src/desktopAdapter.ts`
- `frontend/src/useDeviceBook.ts`
- `frontend/scripts/local-host.mjs`
- `frontend/native/`
