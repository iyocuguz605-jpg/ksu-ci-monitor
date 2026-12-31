# KernelSU CI 监控

一个 Android 小工具：实时监测 [KernelSU](https://github.com/tiann/KernelSU) 官方 main 分支的 CI 构建版本，并在有新提交时通知。

## 功能

- **版本监测**：显示 `vX.Y.Z-N-gSHA` 形式的版本号（N = 距最近 tag 的提交数）、versionCode、最新提交与提交说明
- **后台轮询**：每 30 分钟检查一次（WorkManager），发现新提交发通知
- **下载 APK**：一键下载最新 CI 构建的 `manager` APK（走 nightly.link 匿名下载，无需 token），带进度条
- **构建状态检查**：下载前会核对最新提交是否已构建完成，未完成时提示
- **SHA256 校验**：下载完成后自动用 GitHub Actions artifacts 的 `digest` 比对下载产物哈希，不一致直接报错
- **更新内容**：展示上个版本到当前版本之间的提交列表（点击「查看更新内容」）

## 版本号如何得出

```
版本号   = 最近 tag + "-" + 距 tag 提交数 + "-g" + 短 SHA
versionCode = 正式版 versionCode + 距 tag 提交数
```

数据全部来自 GitHub 公开 API（`commits`、`compare`、`releases`），不写死版本号，官方发新 tag 后会自动适配。

## 构建

需要 JDK 17+ 与 Android SDK（compileSdk 34）。

```bash
./gradlew assembleDebug
```

APK 输出在 `app/build/outputs/apk/debug/app-debug.apk`。

## 说明

- 包名为 `com.example.ksucimonitor`，自行发布前建议改成自己的包名。
- APK 下载依赖 [nightly.link](https://nightly.link) 匿名转发 GitHub Actions 产物，因此拿到的是「最新成功构建」，在最新提交的 CI 还没跑完时会比监测到的版本慢一档（App 会提示）。
