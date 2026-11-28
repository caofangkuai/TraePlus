# TraePlus

TraePlus 是一个 Android 端的 Trae 多账号管理与内置浏览工具，包名 `com.cfks.traeplus`。

## 功能

- 账号管理：添加（粘贴 `X-Cloudide-Session` / 网页授权登录 / SOLO 授权码登录）、导入导出 JSON、改名、删除。
- 批量操作：刷新、签到、绑定 PC、删除。
- 列表交互：点击账号项直接打开；长按账号项进入多选。
- 内置 WebView：注入账号会话打开 trae.cn，支持 blob / dataURL / 远程文件下载，下载时可通过系统文件选择器自定义文件名与保存路径。
- 网页文件上传：页面 `<input type="file">` 会调起系统文件选择器，支持多选与 accept 类型过滤。
- 旧内核兼容：内置 polyfill，并按需转译站点新语法，兼容较旧的 Android System WebView。
- 设置（主页）：调试模式（Eruda 控制台与详细日志）、页面报错红条、查看诊断、SOLO 授权码登录。
- 会话保护：
  - 每次进入 trae.cn 页面前检查并补种 `X-Cloudide-Session`；
  - 捕获网页 `GetUserToken` 401 后自动补种并重试一次；
  - 拦截网页端 `Logout` 请求，避免 dashboard 的 UID 融合校验（`GetUIDFusionTicket` 429）后网页主动注销会话。

## 构建

环境要求：

- JDK 17
- Android SDK（compileSdk 36，minSdk 26）
- Gradle 8.x

```bash
export ANDROID_HOME=/path/to/android-sdk
gradle assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

说明：

- `gradle.properties` 中包含本机 Java 路径与代理配置，换机器构建时请按需修改或删除对应行。
- 签名使用 `keystore/traetools.p12`，口令见 `app/build.gradle`。若要对外分发，请替换为你自己的签名密钥。

## 使用

1. 右上角「＋ 添加」：粘贴 Session，或使用网页授权 / SOLO 授权码登录。
2. 点击账号项直接打开 Trae；长按进入多选后可批量签到、绑定 PC、删除。
3. 主页「设置」中可开启调试模式、报错红条、查看诊断。
4. 下载文件时会弹出系统保存面板，可自定义文件名和目录。

## 注意

- 网页端的「退出登录」被本地拦截，不会注销服务端会话；移除账号请在 App 的账号列表里删除。
- SOLO 授权码登录走 Authorization Code + PKCE，换取的是 Cloud-IDE-JWT；若能同时取到 `X-Cloudide-Session` 会直接添加账号，否则只展示 Token。

## 免责声明

本项目仅供学习与个人账号管理使用。请遵守 Trae 服务条款，不要用于批量注册、绕过风控或其他违规用途。账号 Session 属于敏感凭据，请勿分享导出的账号文件。
