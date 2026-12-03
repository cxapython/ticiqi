# Android 1.2 源码快照

此分支用于审阅提词相机 1.2 的源码、资源布局和测试，不包含完整的第三方 SDK 或已签名 APK。

- Android 版本：`versionName=1.2`，`versionCode=3`。
- 普通 GPU 与 M3 路径默认比较皮肤蒙版来源帧与当前画面的亮度、色差；正式版不依赖调试菜单。
- 仅克隆本分支不足以重建已验收的 APK。编译还需要与 Java 接口匹配的 SDK（构建文件使用 `app/libs/mtlab/mtai-interface.jar`）；运行需要对应的 arm64 原生库、模型与滤镜资源。部分仪器测试还依赖未随此快照提供的测试素材。
- 依赖配置齐备后：`./gradlew :app:testReleaseUnitTest :app:assembleRelease`。预览运动回归见 `DefaultMaskMotionTest`。
