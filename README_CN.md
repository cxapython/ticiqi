# 中文提词相机

离线 Android 提词器与相机。默认界面为简体中文，即使系统设为英文；系统的权限弹窗、键盘与文件选择器仍使用系统语言。应用包名 `com.wltechblog.teleprompter.cn`，可与 wltb 原版并装，最低支持 Android 7.0（API 24）。

## 使用

1. 点 **编辑稿件**，直接输入或用 **粘贴** 把文本插入光标处，再点 **保存并返回**。保存的是一份应用私有草稿，下次打开恢复；清空后保存可删除稿件内容。退出未保存的编辑时会提示确认。
2. 也可 **导入 TXT**。支持 UTF-8（带或不带 BOM），稿件上限 128 KiB。导入成功会替换并保存当前草稿；导入失败、文件为空或取消选择时，原稿保留。
3. 点 **开始滚动**，拖速度滑块立即生效。滚动时可以直接拖稿件定位，松手继续；也可用 **暂停滚动**、**继续滚动** 和 **回到开头**。
4. 点 **启用相机** 按系统提示授权，默认打开前摄，后摄可手动切换；设备只有一颗镜头时用可用的镜头。允许相机但拒绝麦克风时仍可预览和提词。录像需要麦克风权限，Android 7–9 还需要存储权限。
5. 默认相机铺满屏幕，稿件叠在预览上方。**设置**里可切换小窗相机、调整字号、默认滚速和稿件底色不透明度。录像时保留暂停、调速和 **停止录制** 按钮。MP4 带原声，保存在公共相册的 `Movies/TeleprompterCN`，不含稿件或按钮。App 无网络权限、无账号、无系统悬浮窗；录像不在后台继续。

## 本地构建与验证

使用 JDK 17、Gradle 8.14.4、Android SDK Platform 34 和 Build Tools 34.0.0。仓库使用 AGP 8.7.3、Kotlin 2.0.20、CameraX 1.3.4，已固定各依赖版本；首次构建会从 Google Maven、Maven Central 或 Gradle Plugin Portal 取所需依赖。

```sh
export ANDROID_HOME="$HOME/Library/Android/sdk" # 按本机路径修改
./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
# 已有系统 Gradle 8.14.4 且工作目录受沙盒限制时，也可直接使用：
mkdir -p .gradle/android
ANDROID_USER_HOME="$PWD/.gradle/android" \
  gradle --no-daemon --no-watch-fs -Pkotlin.compiler.execution.strategy=in-process \
  :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

- Debug APK：`app/build/outputs/apk/debug/app-debug.apk`；配套源码归档：`build/distributions/teleprompter-cn-source.tar.gz`。归档包括构建配置、Gradle wrapper、完整源码、资源、测试与许可；不含本机密钥、SDK、Gradle 缓存或 `local.properties`。重新构建会使用构建机的调试签名，APK 字节未必与交付件相同。
- 测试报告：`app/build/reports/tests/testDebugUnitTest/index.html`；Lint 报告：`app/build/reports/lint-results-debug.html`。
- `aapt dump badging`、`aapt dump permissions` 可核对 APK 的包名、默认中文标签和权限；`aapt2 dump resources` 可核对默认字符串资源；`apksigner verify --verbose --print-certs` 验证 Debug APK 签名。
- 合成隔离：`activity_main.xml` 中 `PreviewView` 与提词界面是不同的视图分支。`MainActivity` 只给 CameraX `Preview` 接上 `PreviewView` 的表面；`VideoCapture<Recorder>` 从相机流编码并写入文件，不对 UI 或屏幕做采集。该分离已做源码和 APK 资源检查，最终画质与真机录制仍需核对。

### 待真机验证

- 英文系统、小屏及横屏下操作一遍：编辑或粘贴中文稿，保存、结束进程后重开；测试 UTF-8 TXT、空稿、拒绝权限和从设置恢复授权。
- 分别用前后摄、全屏和小窗录制。录制中手动拖动、实时调速、暂停与继续，检查停止按钮始终可达。
- 在 Android 7–9 与 Android 10+ 各验证一次：相册出现 `Movies/TeleprompterCN` 的 MP4，声音与方向正确，逐帧或回放确认稿件和按钮未进入成片。另测退到后台时是否正常结束保存。

## 来源与许可

- 基于 [wltb-teleprompter](https://github.com/wltechblog/wltb-teleprompter) v1.1.0，基线提交 `f05e56f`。原项目署名 **Copyright (C) 2026 Josh at WLTechBlog** 保留在 [`LICENSE`](LICENSE) 和原有代码文件中。本衍生项目遵循 **GPL-3.0-or-later**；完整 GPLv3 文书见 [`COPYING`](COPYING)。如分发 APK，请随附对应源码及许可，或按 GPL 提供对应源码。
- 只读参考 [CueCam](https://github.com/lustsazeus-lab/CueCam) `3ca80417ac937bcdfbb4d475dca441d7edcf9e63`（Apache-2.0），主要参考中文稿编辑与「相机预览上叠稿」的交互。这里的实现与图标独立编写，没有搬用 CueCam 源码、资源或旧 APK。保留 CameraX 的内置相机录制方式，未接入 CueCam 的系统悬浮窗。
