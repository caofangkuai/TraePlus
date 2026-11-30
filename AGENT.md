# AGENT.md — TraePlus 交接文档

面向接手这个仓库的开发者/AI Agent。读完这份文档应能独立构建、修改和发版。

## 1. 项目概览

- 名称：TraePlus（Android 应用）
- 包名：`com.cfks.traeplus`，`versionCode 2` / `versionName 1.1.0`
- 定位：Trae 多账号管理 + 内置 WebView 客户端
- 仓库：https://github.com/caofangkuai/TraePlus
- 技术栈：Java 17 + Android SDK（compileSdk 36，minSdk 26，targetSdk 36），AGP 8.13.2，无 Kotlin

功能清单：

- 账号添加：粘贴 `X-Cloudide-Session`、SOLO 登录（PKCE）
- 账号管理：改名（仅本地）、删除、导入/导出 JSON
- 批量：刷新、签到、绑定 PC、删除
- 列表交互：点击账号项 = 直接使用；长按 = 多选
- 内置 WebView 打开 trae.cn，注入账号会话
- 下载：SAF 系统文件选择器，自定义文件名/路径
- 上传：网页 `<input type="file">` 调起系统文件选择器（支持多选/accept）
- 设置（主页入口）：调试模式（Eruda）、报错红条、查看诊断
- 会话保护：cookie 补种、`GetUserToken` 401 自动重试、拦截网页端 `Logout`
- 旧内核兼容：polyfill + 按需 Babel 转译（兼容 Chrome 91 级 WebView）

## 2. 构建与签名

### 环境

- JDK 17（AGP 8.13 要求；系统默认 Java 可能是 25，务必用 17）
- Android SDK，设置 `ANDROID_HOME`
- Gradle 8.14.x（仓库未带 wrapper）

### 命令

```bash
cd /workspace/TraeTools
ANDROID_HOME=/opt/android-sdk gradle --no-daemon assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

### 注意：gradle.properties 是本机的

仓库里的 `gradle.properties` 包含构建机的 `org.gradle.java.home` 和代理配置，换机器必须改，否则 Gradle 起不来。只保留以下内容也能构建（依赖走环境代理）：

```properties
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
android.nonTransitiveRClass=true
android.defaults.buildfeatures.buildconfig=false
```

### 签名

- keystore：`keystore/traetools.p12`（PKCS12，alias `traetools`，store/key 口令均为 `traetools`）
- 配置在 `app/build.gradle` 的 `signingConfigs.release`，debug 也复用该签名
- 该 keystore 已随仓库公开；正式对外分发前应更换自己的签名

## 3. 代码结构

`app/src/main/java/com/cfks/traeplus/`

| 文件 | 职责 |
| --- | --- |
| `App.java` | Application；启动时清理 WebView 缓存；提供 `io()` / `serial()` 线程池 |
| `MainActivity.java` | 主页：账号列表、添加/导入/导出、批量操作、设置弹窗、SOLO 登录入口、改名 |
| `AccountAdapter.java` | 列表适配器；点击整行回调 `onUse`，长按 `toggle` 选择 |
| `Account.java` | 账号模型（session、name、deviceId、credits、绑定状态等）与 JSON 序列化 |
| `AccountStore.java` | 账号持久化（SharedPreferences + JSON）；启动时保证 deviceId 唯一 |
| `ApiClient.java` | 所有 HTTP API：取 token、资料、积分、签到、SOLO PKCE/ExchangeToken |
| `PcBinder.java` | 「绑定 PC」流程（Frontier WebSocket 注册/写回） |
| `FrontierSocket.java` | Frontier WebSocket 客户端（握手、帧读写） |
| `AuthLoginActivity.java` | SOLO 登录（PKCE），回调取授权码/会话返回 |
| `WebActivity.java` | 核心：WebView 配置、cookie 注入、hook 注入、下载、上传、兼容处理 |
| `WebBridge.java` | 注入到页面的 `TraeToolsBridge`：日志、会话过期、token 401/200 回调 |
| `PageCompat.java` | 拦截 JS 资源、缓存、判断是否需要 Babel 转译、首页探测 |
| `BabelEngine.java` | 隐藏 WebView 里跑 Babel，把新语法转成旧内核可执行代码 |
| `AvatarLoader.java` | 头像下载 + 圆形裁剪 + LruCache |
| `Utils.java` | Session 提取、toast、文件名清洗、设备号生成、时间工具 |
| `Ui.java` | edge-to-edge insets 处理 |

资源：

- `assets/polyfill.js`：通用 polyfill（含 `AbortSignal.prototype.throwIfAborted` 等，缺失会导致白屏）
- `assets/eruda.js`：调试控制台，仅调试模式注入
- `assets/babel.min.js` + `babel_engine.html`：旧内核转译引擎

## 4. 关键流程

### 4.1 添加账号

1. 粘贴 Session：`Utils.extractSession` 清洗，`AccountStore.add` 保存并分配唯一 `deviceId`。
2. SOLO 登录：生成 PKCE verifier/challenge，打开 `https://www.trae.cn/authorization?...auth_from=solo...`；回调命中后从 `authCodeInfo`（JSON，取 `AuthCode` 字段）或旧版 `code` 参数取授权码，POST `https://api.trae.cn/trae/api/v3/oauth/ExchangeToken` 换 Cloud-IDE-JWT。能同时拿到 `X-Cloudide-Session` 就直接添加账号，否则弹窗展示/复制 JWT。

   注意：带 PKCE 参数时，新版网页不再回调 `?code=`，而是回调 `?authCodeInfo=<JSON>`（与桌面端 `convertCredentialToUserInfo` 一致）。若回调里既没有授权码、也解析不到会话，才提示失败；只要网页登录已补种会话，就按登录成功继续添加账号。

   ExchangeToken 的 `DeviceInfo.DevicePublicKey` 必须为非空 EC P-256 SPKI PEM，请求头只需 `Content-Type: application/json` 与 `x-cloudide-token: ""`（对齐桌面端 `getHeaders("")`）；否则服务端返回 `Device proof required.`。会话已可用但 Token 换取失败时，弹出可复制的错误弹窗，由用户选择「重试」或「直接添加账号」。

   SOLO 登录绑定的 `deviceId` 会随结果回传并写入账号，赠送权益/签到都要沿用同一个设备号。

### 4.1.2 Babel 缓存有效期

`PageCompat` 的 Babel 转译缓存默认 48 小时过期（`PageCompat.DEFAULT_TTL_HOURS`），设置页可调（6/12/24/48/72 小时、7 天），写入 `web_prefs` 的 `babel_cache_hours`。有效期同时用于清理策略：过期后再保留 6 小时缓冲才删除文件。

### 4.1.1 登录赠送积分（桌面端 SOLO 自动发放）

桌面端 SOLO 登录后会走「权益刷新 → 判断可领 → 领取」三步，缺一步就领不到额度（与桌面端 `entitlementManagementService` 一致）：

1. `POST https://api.trae.cn/trae/api/v2/pay/ide_user_pay_status`，body `{"trae_client":"Lite","device_id":"<设备号>"}`。**该请求桌面端只带 `Content-Type` + `Authorization`（`Cloud-IDE-JWT <jwt>`），不带 `x-device-*` 头**（`desktopPayHeaders`）。
2. 响应 `commercial_activities[]` 中 `activity_type=101` 的 `work_extra`：`grantable=true` 且 `granted!=true` 才需要领取；`general_credits` 即赠送额度（500），`prize_text` 是展示文案。
3. `POST https://api.trae.cn/trae/api/v2/pay/grant_work_benefit`，body `{"trae_client":"Lite","device_id":"<设备号>"}`，返回 `code=0` 即领取成功。此请求**要带** `x-device-id / x-device-type / x-os-version / x-app-version`（`liteHeaders`）。

除 101 之外，桌面端 SOLO 侧还有三条活动链路，App 需一并覆盖（`ensureWorkBenefit` 内串联）：

- `POST /trae/api/v2/ug/activity/info`，body `{"version_code":"3.4.25","req_source":2}`，取 `data.commercial_activities[]`（桌面端 `_requestCommercialActivity("activity_info")`）。
- `POST /trae/api/v2/ug/activity/action`，body `{"activity_id":"<id>","req_source":2}`，领取 `work_extra.grantable=true && granted!=true` 的活动（桌面端 `handleCommercialActivity`）。
- `POST /trae/api/v2/ug/work_fission/grant`，body `{"activity_id":"<id>"}`，仅 103 号活动（桌面端 `_tryGrantWorkFissionCredits`）。
- `POST /trae/api/v2/pay/switch_cn_billing_version`，body `{"trae_client":"Lite","device_id":"<id>","req_source":2,"client_version":"3.4.25"}`，仅在 pay_status 返回 `is_credits_billing!=true`（旧计费版本）时调用。

**Token 口径（关键）**：桌面端 SOLO 的业务请求用的是 SOLO OAuth 换取的 `Cloud-IDE-JWT`（scope=marscode），不是网页会话 `GetUserToken` 的 Token。App 因此在 `Account` 里持久化 `soloToken`（SOLO 登录时由 `AuthLoginActivity` 回传），`ensureWorkBenefit(token, deviceId, soloToken)` 优先用 `soloToken`；SOLO Token 失效（401）时回落到会话 Token。账号若不是通过「SOLO 登录」添加（没有 `soloToken`），服务端可能不下发 SOLO 赠送活动，诊断日志会明确提示。

**activity/info 的活动分流**（`ensureWorkBenefit` 内按 `activity_type` 走不同领取口）：

| type | 活动 | 领取口 |
| --- | --- | --- |
| 101 | `work_lite_*` 登录赠送额度 | `grant_work_benefit` |
| 103 | `work_fission_*` 裂变 | `work_fission/grant` |
| 其它 | `new_user_credits` / `send_message_reward` 等 | `ug/activity/action` |

活动是否有效用 `Enabled` + `start_time_ms`/`end_time_ms` 判断，时间基准取 `pay_status` 的 `server_time_ms`（避免本机时钟偏差）；`granted=true` 或已过期的活动一律跳过。`work_fission/grant` 需要 `pay_status.enable_fission=true` 才有意义。

App 侧：`ApiClient.ensureWorkBenefit(token, deviceId, soloToken)` 封装了上面全部链路，添加账号与批量刷新时都会调用，领取成功会提示（`WorkBenefit.source` 记录实际发放成功的链路）。积分余额改为桌面端同款 `POST /trae/api/v2/pay/ide_user_ent_usage`（body `{"require_usage":true,"req_source":2}`），解析 `total_balance` / `user_entitlement_pack_list`；签到 `POST /trae/api/v2/ug/checkin_credits/claim` 补上 `{"req_source":2}` 与设备头。

### 4.2 打开账号

`MainActivity.onUse` → `WebActivity`（EXTRA_SESSION / EXTRA_NAME）→
`injectCookiesAndLoad`：清洗 session → 写 `X-Cloudide-Session` 到 `www.trae.cn` → 等 CookieManager 可读 → `loadUrl(HOME_URL)`。

### 4.3 会话保护（重要）

- `onPageStarted`：进入 `https://www.trae.cn/` 前调用 `ensureSessionCookie()`；cookie 缺失/为空才补种，已有值不覆盖。
- hook 监听 `GetUserToken`：
  - 401 → `WebBridge.tokenUnauthorized` → 原生补种 cookie 并 `reload()` 一次；
  - 重试后仍 401 → 弹「登录已过期」，提示回账号列表重新登录；
  - 200 → `tokenOk` 复位重试状态。
- `shouldInterceptRequest` 拦截 `POST /cloudide/api/v3/trae/Logout`，本地返回 200（含 CORS 预检处理）。原因：dashboard 的 `GetUIDFusionTicket` 达到次数上限返回 429 后，网页会主动 Logout 注销服务端会话，随后所有接口 401。拦截后服务端会话不会被作废。
- 副作用：网页里的「退出登录」也被拦截；移除账号请在 App 列表里删除。

### 4.4 下载

- `onDownloadStart` → `promptSaveHttp` → SAF `CreateDocument` → `downloadUrlTo`（带 UA/Cookie）
- blob/dataURL → hook 解码为 base64 → `handleBlobDownload` → `promptSaveBytes` → 写入用户选择的 URI

### 4.5 文件上传

- `WebChromeClient.onShowFileChooser` + `ActivityResultContracts.StartActivityForResult`
- 使用 `ACTION_GET_CONTENT`，支持 `MODE_OPEN_MULTIPLE`；`accept` 转 MIME（扩展名走 `MimeTypeMap`）
- 结果支持 ClipData 多选；取消/异常必须回调空值，否则页面 file input 会卡死

## 5. 兼容与坑

- WebView 兼容的核心是 `polyfill.js` + `PageCompat`/`BabelEngine`。新增 JS 特性兼容问题时优先补 polyfill，不要改站点资源。
- 曾经的白屏根因是 `AbortSignal.prototype.throwIfAborted` 缺失（Chrome 91），已补。
- 必须使用移动端 UA：强制桌面 UA 会让 trae.cn 返回桌面资源，文件图标巨大、布局异常。`PageCompat.setUaOverride` 仅用于内部探测。
- Eruda 默认关闭，仅 `debug_mode=true` 时在 `onPageFinished` 注入；默认不自动展开。
- 报错红条默认关闭；`window.__ttSetErrBar` 控制，关闭时不渲染 DOM。
- 设备号：`AccountStore.ensureUniqueDeviceIds()` 启动时校验，重复/非法会重新生成。
- 所有对 `api.trae.cn` 的 401 日志都会打到诊断里；排查时先看「设置 → 查看诊断」。
- `shouldInterceptRequest` 里对 `icube-api.bytedance.net` 返回 404，是刻意屏蔽内网探测，不要删。

## 6. 发版流程

1. 修改 `app/build.gradle`：`versionCode +1`，更新 `versionName`。
2. 构建：

   ```bash
   cd /workspace/TraeTools
   ANDROID_HOME=/opt/android-sdk gradle --no-daemon assembleRelease
   cp app/build/outputs/apk/release/app-release.apk /workspace/TraePlus-<版本>.apk
   md5sum /workspace/TraePlus-<版本>.apk
   /opt/android-sdk/build-tools/36.0.0/apksigner verify --print-certs /workspace/TraePlus-<版本>.apk
   ```

3. 提交并推送 `main`。
4. 创建 GitHub Release（tag `v<版本>`），上传 APK 资产，Release 说明写变更点和 MD5。
5. 认证使用环境变量 `GH_TOKEN`，不要把 token 写进仓库、脚本或 Git remote。

## 7. 已知限制

- SOLO 登录如果只换到 JWT、没有 `X-Cloudide-Session`，只能展示/复制 JWT，不能直接当账号用。
- `GetUIDFusionTicket` 的 429 是账号级限制，App 无法绕过；表现为 dashboard 用量页可能加载不出，但会话不会再被登出。
- 改名只改本地显示名，不调用服务端接口。
- 无 Gradle wrapper、无 CI；发版靠本地构建 + 手动 Release。

## 8. 修改约定

- 只改必要代码，保持 Java + 现有风格；不要引入 Kotlin 或新框架。
- 涉及 WebView 行为改动，必须同时检查：polyfill 注入、hook 注入时机（`onPageStarted` / document-start）、下载/上传回调是否仍然闭环。
- 发布前至少验证：能添加账号、能打开 WebView、能下载、能上传、`GetUserToken` 不 401。
