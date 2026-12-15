# 构建 Android Demo

需要 Windows、Git Bash、JDK 17、Android SDK Platform 36 和 Build Tools 36.0.0。SDK 可通过环境变量 `ANDROID_SDK_ROOT` 或 `ANDROID_HOME` 指定。

在源码根目录运行：

```bash
./gradlew test
bash tools/build-apk.sh
```

首次构建需要下载 Gradle 和公开依赖。Gradle 编译 Kotlin，Android SDK 工具负责打包资源、转换 DEX 和签名。

产物位于 `deliver/flowledger-debug.apk`。打包脚本会在本机 `build/` 目录生成调试签名，请保留它以覆盖安装自己的后续构建。签名不同的 APK 无法覆盖安装。卸载会删除设备上的本地账本，请先确认已导出需要保留的记录。

本仓库包含源码和合成样本。SDK、本机配置、账本、构建目录、签名文件和导出产物均不应提交。
