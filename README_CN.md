# 中文提词相机

离线 Android 提词器与相机。默认界面为简体中文，即使系统设为英文；系统的权限弹窗、键盘与文件选择器仍使用系统语言。应用包名 `com.wltechblog.teleprompter.cn`，可与 wltb 原版并装，最低支持 Android 7.0（API 24）。

## 使用

1.1 的拍摄页参考剪映手机提词拍摄的布局：取景铺底，提词卡靠近镜头，录制和调速留在底部；全屏取景时横屏可把控件移到侧边，小窗模式下则始终在底部。界面与图标为独立实现，未使用剪映素材或标识。

1. 点顶部的 **编辑稿件** 图标，直接输入或用 **粘贴** 把文本插入光标处，再点 **保存并返回**。保存的是一份应用私有草稿，下次打开恢复；清空后保存可删除稿件内容。退出未保存的编辑时会提示确认。
2. 也可点顶部的 **导入稿件** 图标。支持 TXT、旧版 Word（DOC）、DOCX、Markdown、带文字层的 PDF，以及 ODT/FODT、HTML、CSV、TSV、LOG。TXT 可用 UTF-8、带 BOM 的 UTF-16 或 GB18030。导入在本机提取纯文本并保留主要段落，不保留图片或样式；扫描 PDF 需先做 OCR。稿件上限 128 KiB，PDF 最多 300 页。导入失败、文件为空或取消选择时，原稿保留。
3. 点快门左侧的 **播放**，拖底部速度滑杆立即生效，录制中也可调速。滚动时可以直接拖稿件定位，松手继续；也可用 **暂停滚动**、**继续滚动** 和 **回到开头**。
4. 首次点中央圆形快门上的 **启用相机** 按系统提示授权。默认打开前摄，点顶部 **翻转镜头** 可切换后摄；设备只有一颗镜头时用可用的镜头。允许相机但拒绝麦克风时仍可预览和提词。录像需要麦克风权限，Android 7–9 还需要存储权限。
5. 默认相机铺满屏幕，稿件叠在预览上方。**设置**里可切换小窗相机、调整字号、默认滚速和稿件底色不透明度。开录前可点顶部星光图标设置 **录像美颜**：磨皮和提亮可单独设置；美型包括精修瘦脸、大眼、缩额头、缩鼻翼、下巴长短和收下颌（下巴负值缩短、正值拉长，0 为关闭）。点「一键自然美颜」会同时更新两个分页：磨皮 26、提亮 22、瘦脸 16、大眼 13、缩鼻翼 10、收下颌 8，缩额头与下巴长短归零。此时只是预览，仍可切换分页微调。「取消」恢复原档位，「应用美颜」后效果会进入 MP4 成片；前后摄均离线追踪单人脸，未检测到人脸时自动撤掉形变。缩额头结合本地头发分割判断发际线，刘海遮挡时自动减弱或暂停；没有可用的发际线时使用较弱的关键点估算。点红色圆形快门开始录制，出现计时后再点中央方形按钮停止；播放/暂停、回顶部与调速仍可用。MP4 带原声，保存在公共相册的 `Movies/TeleprompterCN`，不含稿件或按钮。App 无网络权限、无账号、无系统悬浮窗；录像不在后台继续。
   小窗模式默认把阅读空间留给稿件，相机默认停在阅读区右下角，底部控件不会被挤窄。直接拖相机小窗可移动预览，拖相机左上角的斜线手柄可缩放；拖「提词稿」标题可移动稿件，拖右下角可缩放正文区域，滑动正文仍然是滚动。布局会保留到下次打开，长按相机小窗或稿件标题可恢复默认。

## 本地构建与验证

使用 JDK 17、Gradle 8.14.4、Android SDK Platform 34 和 Build Tools 34.0.0。仓库使用 AGP 8.7.3、Kotlin 2.0.20、CameraX 1.3.4，已固定各依赖版本；首次构建会从 Google Maven、Maven Central 或 Gradle Plugin Portal 取所需依赖。

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 17)" # macOS；其他平台指定本机 JDK 17
export ANDROID_HOME="$HOME/Library/Android/sdk" # 按本机路径修改
./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
# 已有系统 Gradle 8.14.4 且工作目录受沙盒限制时，也可直接使用：
mkdir -p .gradle/android
ANDROID_USER_HOME="$PWD/.gradle/android" \
  gradle --offline --no-daemon --no-watch-fs -Pkotlin.compiler.execution.strategy=in-process \
  :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

离线命令要求 SDK 和 Gradle 依赖已缓存；`ANDROID_USER_HOME` 指向仓库的可写目录，原调试签名规则不变。已有 APK 的覆盖安装需使用相同的调试证书。本机 1.0 交付 APK 使用 `$HOME/.android/debug.keystore`；若全局目录不可写，可用 `install -m 600 "$HOME/.android/debug.keystore" "$ANDROID_USER_HOME/debug.keystore"` 将其复制到一个全新的、未跟踪的 `ANDROID_USER_HOME`，再运行离线构建。不要把密钥加入 Git 或源码归档。

- Debug APK：`app/build/outputs/apk/debug/app-debug.apk`；1.1 交付 APK 另存为 `build/distributions/teleprompter-cn-1.1.apk`，不覆盖 1.0。配套源码归档与 APK 一同分发。归档包括构建配置、Gradle wrapper、完整源码、资源、测试与许可；不含本机密钥、SDK、Gradle 缓存或 `local.properties`。重新构建会使用构建机的调试签名，APK 字节未必与交付件相同。
- 测试报告：`app/build/reports/tests/testDebugUnitTest/index.html`；Lint 报告：`app/build/reports/lint-results-debug.html`。连接 Android 设备后可运行 `./gradlew :app:connectedDebugAndroidTest`，验证文档提取、中文换行和异常处理。
- `aapt dump badging`、`aapt dump permissions` 可核对 APK 的包名、默认中文标签和权限；`aapt2 dump resources` 可核对默认字符串资源；`apksigner verify --verbose --print-certs` 验证 Debug APK 签名。
- 合成隔离：`activity_main.xml` 中 `PreviewView` 与提词界面是不同的视图分支。`MainActivity` 只给 CameraX `Preview` 接上 `PreviewView` 的表面；`VideoCapture<Recorder>` 从相机流编码并写入文件，不对 UI 或屏幕做采集。该分离已做源码和 APK 资源检查，最终画质与真机录制仍需核对。

### 待真机验证

- 英文系统、360 × 640 dp 竖屏、横屏和较大系统字号下各操作一遍；确认不滑动页面也可触达快门与速度滑杆：编辑或粘贴中文稿，保存、结束进程后重开；测试 UTF-8 TXT、空稿、拒绝权限和从设置恢复授权。
- 分别用前后摄、全屏和小窗录制。录制中手动拖动、实时调速、暂停与继续，检查停止按钮始终可达。
- 在 Android 7–9 与 Android 10+ 各验证一次：相册出现 `Movies/TeleprompterCN` 的 MP4，声音与方向正确，逐帧或回放确认稿件和按钮未进入成片。另测退到后台时是否正常结束保存。

## 来源与许可

- 基于 [wltb-teleprompter](https://github.com/wltechblog/wltb-teleprompter) v1.1.0，基线提交 `f05e56f`。原项目署名 **Copyright (C) 2026 Josh at WLTechBlog** 保留在 [`LICENSE`](LICENSE) 和原有代码文件中。本衍生项目遵循 **GPL-3.0-or-later**；完整 GPLv3 文书见 [`COPYING`](COPYING)。如分发 APK，请随附对应源码及许可，或按 GPL 提供对应源码。
- 录像美颜的 GPU 采样与混合改编自 [GPUPixel](https://github.com/pixpark/gpupixel) v1.3.1，保留 CameraX 的预览与录制功能；美型使用 Apache-2.0 的 MediaPipe Face Landmarker、HairSegmenter 本地模型和独立的 GPU 形变；没有引入原厂相机、美颜相机或抖音 SDK、网络依赖。修改与许可见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) 和 [`LICENSE-GPUPIXEL`](LICENSE-GPUPIXEL)。
- 只读参考 [CueCam](https://github.com/lustsazeus-lab/CueCam) `3ca80417ac937bcdfbb4d475dca441d7edcf9e63`（Apache-2.0），主要参考中文稿编辑与「相机预览上叠稿」的交互。这里的实现与图标独立编写，没有搬用 CueCam 源码、资源或旧 APK。保留 CameraX 的内置相机录制方式，未接入 CueCam 的系统悬浮窗。
