# 中文提词相机

一款离线 Android 提词器。在同一屏幕上看稿、调节滚动速度和录制视频，适合录口播、练习演讲或制作课程。应用默认使用简体中文，无需登录，不申请网络权限。

- 当前版本：`1.1`（`versionCode 2`）
- 系统要求：Android 7.0 或更高版本
- 应用包名：`com.wltechblog.teleprompter.cn`，可与上游原版同时安装

## 怎么用

1. **准备稿件**：点顶部的「编辑稿件」，直接输入或粘贴，点「保存并返回」。也可以点「导入稿件」，选择 TXT、DOC、DOCX、Markdown、PDF、ODT、HTML、CSV 或 TSV 等文件。文档会在本机转换成纯文本，稿件上限 128 KiB。PDF 须有可提取的文字，扫描件不支持 OCR。保存的草稿下次打开会自动恢复。
2. **开始提词**：点快门左侧的播放按钮，用速度滑杆随时调速。滚动和录制时都可以手动拖稿、暂停、继续或回到开头。
3. **录制视频**：首次使用时点「启用相机」并授权。默认使用前置镜头，点「翻转镜头」可切到后置。点顶部星光图标打开「录像美颜」，开录前可分别调节「磨皮提亮」「精修瘦脸」「大眼」「缩额头」，每项 0–100，0 为关闭；效果同步作用于取景和成片，未检测到人脸时不改变脸型，缩额头遇到刘海遮挡会减弱或暂停。点红色快门开始录制，再点方形停止按钮结束。带声音的 MP4 保存在相册的 `Movies/TeleprompterCN` 目录，提词稿和操作按钮不会出现在成片里。
4. **调整显示**：在「设置」里调整稿件字号、默认滚动速度和稿件底色不透明度，也可以在全屏取景与相机小窗之间切换。小窗模式下，稿件默认铺满阅读区，相机默认停在阅读区右下角；录制与调速区始终在底部，不给小窗让位。可在阅读区拖动相机小窗和稿件，拖相机左上角的斜线手柄可缩放；拖「提词稿」标题移动稿件、拖稿件右下角改变大小，滑动正文仍然是滚动。位置和大小会保存，长按相机小窗或稿件标题可恢复各自的默认布局。

### 权限

| 权限 | 用途 |
| --- | --- |
| 相机 | 取景和录制视频 |
| 麦克风 | 为录制的视频收音 |
| 存储（仅 Android 7–9） | 将视频保存到公共相册 |

不授予相机权限也能使用提词功能；不授予麦克风权限仍可预览相机，但不能录制。

## 构建和安装

准备 JDK 17、Android SDK Platform 34 和 Build Tools 34.0.0。项目自带 Gradle Wrapper；设置 `ANDROID_HOME`，或在 `local.properties` 中用 `sdk.dir` 指定本机 SDK 路径。使用 Windows 时，将 `./gradlew` 换成 `gradlew.bat`。

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

生成的调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。在 Android 手机上开启 USB 调试、连接电脑并确认授权后，可用 Android SDK Platform-Tools 中的 `adb` 安装：

```sh
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

覆盖安装需要新旧 APK 使用相同的签名。离线构建、签名校验和真机测试清单见 [开发与验证说明](README_CN.md)。

## 来源与许可

本项目基于 [wltb-teleprompter](https://github.com/wltechblog/wltb-teleprompter) v1.1.0（`f05e56f`），保留原作者署名 **Copyright (C) 2026 Josh at WLTechBlog**。中文稿件编辑与相机叠稿的交互参考了 [CueCam](https://github.com/lustsazeus-lab/CueCam)，实现独立编写。

代码采用 **GPL-3.0-or-later** 许可，见 [LICENSE](LICENSE) 和 [GPLv3 全文](COPYING)。分发 APK 时，请按 GPL 提供对应源码。
