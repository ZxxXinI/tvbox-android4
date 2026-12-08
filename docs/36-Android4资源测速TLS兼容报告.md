# TVBox4.1+ Android 4.x 资源测速 TLS 兼容报告

调查与修复日期为 2026-12-08，时区为北京时间。对照版本为 GitHub 公开版 v0.0.9（versionCode 10）。

## 现象

[Issue #3 的后续反馈](https://github.com/ZxxXinI/tvbox-android4/issues/3#issuecomment-7487325620) 显示，康佳 Android 4.3 电视升级到 v0.0.9 后能正常进入应用。同一 Wi-Fi 下，用户用同一版本并行测速三轮，Android 11 手机有 16–18 个源可用，电视有 4–6 个。截图中的两台设备均测试了 21 个源。

资源测速调用 MacCMS 片库接口，读取第一页影片列表。请求的单源预算为 4 秒，界面的「请求失败」会合并显示握手失败、HTTP 错误等情况。旧系统的握手异常通常在 1 秒内出现，因此延长超时无法解决本次兼容差异。[测速代码](../app/src/main/java/com/tvbox/android44/data/repository/HomeSourceBenchmark.java)

## 根因

v0.0.9 已显式启用 TLS 1.2。抓取的 Android 4.3.1 握手显示，客户端发送了 TLS 1.2 和 SNI，但套件列表只有能在该系统上与 OkHttp 默认列表匹配的 RSA 类套件。OkHttp 3.12.13 的默认列表包含 ECDHE-ECDSA 的 AES-GCM 和 ChaCha20 套件，省略了 Jelly Bean 和 KitKat 已支持的 ECDHE-ECDSA AES-CBC 套件。旧系统无法提供默认列表里的 ECDSA 套件时，就无法和只接受 ECDSA 的源站完成握手。[Android SSLSocket 套件支持表](https://developer.android.com/reference/javax/net/ssl/SSLSocket#cipher-suites) · [OkHttp 3.12.13 配置源码](https://raw.githubusercontent.com/square/okhttp/parent-3.12.13/okhttp/src/main/java/okhttp3/ConnectionSpec.java)

固定使用 TLS 1.2，并保留证书和主机名验证后，用桌面 OpenSSL 做套件对照。量子、无尽和魔都在只提供 RSA 类 AES-CBC 套件时均失败，加入 ECDHE-ECDSA AES-CBC 后均以 ECDHE-ECDSA-AES128-SHA 握手成功。360 和猫眼在两组配置下均通过。[对照日志](../.gradle/source-probe-20261208/cipher-control.txt)

## 修复

[HttpClients.java](../app/src/main/java/com/tvbox/android44/data/remote/HttpClients.java) 给 API 16–19 的 OkHttp 配置追加两项套件。

- `TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA`
- `TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA`

连接仍由平台 TLS 实现完成。旧设备继续用 TLS 1.2，沿用现有的证书链、受信任根证书及主机名校验。API 20 及以上继续使用原本的 OkHttp 配置。复测的 ClientHello 增加了套件编号 `c009` 和 `c00a`，协议版本仍为 `0303`（TLS 1.2）。[握手记录](../.gradle/source-probe-20261208/fix-client-hellos.txt)

## 验证

使用公开版与按相同版本号构建的签名 Release 测试包，使用同一份在线目录的 21 个 HTTPS 源。测试通过应用进程调用实际 MacCMS 请求实现，沿用 4 秒单源预算和最多 3 个并行请求。四套模拟器共享本机出口，CONNECT 转发只做宿主机域名解析与 TCP 字节转发，TLS 由模拟器直接与源站协商。

| 测试系统 | 修复前可用 | 修复后可用 | 修复后记录 |
| --- | ---: | ---: | --- |
| Android 4.1.2（API 16） | 6/21 | 18/21 | [日志](../.gradle/source-probe-20261208/api16-4000-fixed-20261208.txt) |
| Android 4.2.2（API 17） | 6/21 | 18/21 | [日志](../.gradle/source-probe-20261208/api17-4000-fixed-20261208.txt) |
| Android 4.3.1（API 18） | 6/21 | 18/21 | [日志](../.gradle/source-probe-20261208/api18-4000-fixed-20261208.txt) |
| Android 16（API 36） | 17/21 | 18/21 | [日志](../.gradle/source-probe-20261208/api36-4000-fixed-20261208.txt) |

新版 Android 的基线轮中天涯触发一次超时，后续测试恢复。连续的两个 APK 使用同一套新版系统连接配置。修复后的四套模拟器结果相同，极速返回 HTTP 403，红牛与爱奇艺连接在握手期间被关闭。旧系统恢复的 12 个源包括量子、暴风、天涯、魔都、无尽等，失败变为成功取回片库数据。

Release 构建和 49 项专项测试通过。专项包含新增的套件版本分支断言和现有证书信任回归。Release Lint 报告 0 错误、62 警告。真实康佳固件、Android 4.4 实机与播放流仍需验收。

## 本地测试包

[TVBox4.1+ TLS 兼容 Release 测试包](../dist/TVBox4.1+-v0.0.9-legacy-tls-release-test.apk) 为 v0.0.9（versionCode 10），包名 `com.tvbox.android44`，最低 API 16。证书与公开 v0.0.9 一致，已在模拟器覆盖安装。

- 字节数为 3,085,910。
- SHA-256 为 `d153e4bafe597cf088407aac2c6868517a0db1e519088bcaf112ed5477c4f939`。
