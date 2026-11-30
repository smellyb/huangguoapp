# 黄果短剧 (Android)

基于 Kotlin + Jetpack Compose (Material 3) + AndroidX Media3 构建的纯原生 Android 短剧 / 漫剧客户端。

## 技术栈

- **UI**：Jetpack Compose + Material 3（支持深浅主题与动态取色）
- **播放器与离线缓存**：AndroidX Media3（ExoPlayer + HLS + OkHttpDataSource + 多实例预加载池 + `DownloadService` 离线缓存）
- **网络与加解密**：OkHttp 4 + Kotlinx Serialization + Coil 3 + `dx150-edge-v1` 边缘加密与封面解密拦截器
- **本地持久化**：Room + DataStore Preferences

## 目录结构

```text
app/src/main/java/com/huangguo/app/
  HuangguoApplication.kt   应用入口与依赖容器
  MainActivity.kt          主壳与底部四栏导航（首页 / 追剧 / 搜索 / 我的）
  core/                    加解密（dx150 / 封面解密）、Room 数据库、DataStore、网络与线路测速
  data/                    数据模型、HTML/JSON 解析器与 Catalog / Library / Playback / Update 仓库
  player/                  Media3 播放器池、状态机、离线下载服务与全屏竖滑播放界面
  ui/                      主题、通用组件、线路选择与各业务页面及 AppViewModel
app/src/test/              JUnit 单元测试
```

## 构建与测试

直接使用 Android Studio 打开仓库根目录，或在命令行通过 Gradle 构建（需 JDK 17 与 Android SDK）：

```bash
# 运行单元测试
./gradlew testDebugUnitTest

# 构建 Debug APK（输出至 app/build/outputs/apk/debug/）
./gradlew assembleDebug

# 构建签名 Release APK / AAB
./gradlew assembleRelease
./gradlew bundleRelease
```

Windows 环境可使用 `gradlew.bat` 替代 `./gradlew`。

## 签名配置

- Release 签名配置参考 [`keystore.properties.example`](keystore.properties.example)，复制为 `keystore.properties` 并填入真实密钥信息，或通过环境变量 `ANDROID_KEYSTORE_PATH` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD` 注入。
- `keystore.properties`、`*.keystore` 与 `*.jks` 已纳入 `.gitignore`，不会提交至版本库。
