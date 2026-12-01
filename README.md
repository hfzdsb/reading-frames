# 示数取帧

适用于 Android 10 及以上。选择视频后，每隔 5 秒导出一张带时间标签的图片，可保存到相册或打包为 ZIP。

[查看并下载 ReadingFrames.apk](./ReadingFrames.apk)

## 从源码构建

用 Android Studio 打开仓库根目录并同步 Gradle。项目使用 JDK 17 或 21、Android SDK 36、SDK Build Tools 36.0.0。

在 Windows PowerShell 中运行 `.\gradlew.bat assembleDebug`。

在 macOS 或 Linux 中运行 `./gradlew assembleDebug`。

构建产物位于 `app/build/outputs/apk/debug/app-debug.apk`。自行构建的调试 APK 使用本机的调试签名，和仓库提供的安装包使用不同签名。
