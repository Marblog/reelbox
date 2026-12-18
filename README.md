# Reelbox

一个自用学习的 Android 视频解析播放器：多站点可插拔解析、用户自行保存站点地址、连不上时提示更换地址。

> 仅供个人学习研究。请遵守当地法律及目标站点条款，内容版权归原站点所有。本项目不提供任何站点地址或内容。

## 功能

- 多站点：`VideoSource` 接口 + 每站一个解析器，目前内置 XVideos（HTML 解析）和通用 MacCMS 采集接口（JSON）
- 站点地址由用户填写，保存到 Room 数据库；保存前先测连通性；加载/播放失败时弹窗提示更换地址
- 列表、搜索、自动分页
- 在线播放（Media3 / ExoPlayer，支持 mp4 与 HLS、记住播放进度、横屏全屏、清晰度切换）
- 收藏、观看历史（显示观看进度）
- 人机验证：识别 Cloudflare 等验证页，打开 WebView 由用户手动通过，Cookie 与 OkHttp、播放器、下载器共用
- 下载：mp4 断点续传，以及 HLS（支持 AES-128 解密、4 路并发、分片续传与重试，拼接为 .ts），支持暂停/继续与导出到系统相册 `Movies/Reelbox`
- 备用地址：同一站点可保存多个地址，当前地址连不上时自动切换到可用的备用地址

## 技术栈

Kotlin · Jetpack Compose · Room · OkHttp · jsoup · Media3 · Coil · WorkManager

## 构建

需要 JDK 17+ 与 Android SDK 35。

```
./gradlew assembleDebug
```

APK 输出：`app/build/outputs/apk/debug/app-debug.apk`

## 测试

```
./gradlew testDebugUnitTest
```

## 使用

1. 打开“地址”页，输入站点根地址并保存（MacCMS 站点填其根域名）
2. 回到“首页”，可在左上角切换站点，搜索或滑动浏览
3. 点击封面播放；卡片上可收藏或下载

## 新增站点

在 `source/` 下实现 `VideoSource`（`list`、`search`、`resolvePlayUrl`），并在 `Sources.kt` 中注册即可。

## 已知限制

- 站点改版会导致解析失效，需要更新对应解析器
- 仅支持未加密或 AES-128 加密的 HLS 下载（不支持 SAMPLE-AES 等其他加密），验证码只能由用户在 WebView 中手动完成（严格指纹校验的验证可能通不过）
- 为兼容 http 采集站开启了 `usesCleartextTraffic`

