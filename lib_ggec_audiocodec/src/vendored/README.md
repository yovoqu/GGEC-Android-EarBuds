# vendored：第三方编解码 SDK（只读区）

本目录是 **vendored（内嵌第三方）源码区**，不是本模块的业务代码：

- 两个包名保持不变：`com.bes.opus`（Opus 1.2.1 JNI 绑定）、`com.bes.lame`（LAME 3.100 MP3 编码 JNI 绑定）。
  JNI 入口名由包名 + 类名决定（`Java_com_bes_opus_OpusDecoder_init_1native`、
  `Java_com_bes_lame_Mp3Encoder_nativeInit` 等，见 `src/main/cpp/**`），
  改包名/类名必须同时改 native 符号，属跨语言改动，因此挪目录、不改包。
- 本目录由 `lib_ggec_audiocodec/build.gradle` 的 `sourceSets.main.java.srcDirs` 显式加入编译，
  并由 `checkLibGgecAudioCodecBoundary` 强制：
  1. 本目录之外不得出现 `com.bes.opus` / `com.bes.lame` 的引用（模块外也不允许）；
  2. 本目录内的代码不得 import `com.yovo.lib_ggec_audiocodec.internal.*`（只允许 `api.*`）；
  3. `com.bes` 不得回流 `src/main/java`（vendored 只有一个入口）。
- 对外只经门面 `GgecAudioCodecSdk` / `api/**` 暴露；`com.bes.*` 属于实现细节，与 `internal/**` 同等对待。

修改本目录等同于升级第三方 SDK，需同时核对 `src/main/cpp/**` 与 proguard 规则
（`consumer-rules.pro` 内的 `com.bes.*` keep 规则保证 JNI 方法名不被裁剪/混淆）。
