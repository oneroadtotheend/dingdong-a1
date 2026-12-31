# 离线构建叮咚 A1 的 Android 应用

本仓库提供应用源码和构建入口。准备好相匹配的依赖后，可生成面向 Android 4.4（API 19）、32 位 ARM 的未签名 APK。公开仓库本身无法生成原厂固件，也不包含可直接让原厂机运行整套服务的系统镜像、设备身份或签名密钥。

## 1. 检查环境

在 Linux 或 macOS 上准备 Bash、Python 3.8 以上、JDK 11（`java` 和 `javac` 加入 PATH）、Android SDK Platform 31 和 Build Tools 31.0.0。在终端设置 `ANDROID_SDK_ROOT` 或 `ANDROID_HOME` 指向自己的 SDK。使用其他已安装的兼容 Build Tools 时可设置 `BUILD_TOOLS_VERSION`。

在仓库根目录执行以下命令。预检离线运行，列出缺少的组件，未齐备时返回非零状态。

```bash
bash tools/build.sh --check
```

## 2. 补齐本地输入

只使用你有权使用的文件。把自行准备的依赖放在被 Git 忽略的 `private/` 下。不要把密钥、账号、录音、音箱配置或全量应用数据放进构建资源。

### Java 依赖

从 Maven Central 手动准备下列三个 JAR，放进 `private/deps/`，保持文件名不变。[构建脚本](../tools/build.sh)内固定了三个文件的 SHA-256，校验不符时停止。

- [concentus-1.0.2.jar](https://repo.maven.apache.org/maven2/io/github/jaredmdobson/concentus/1.0.2/concentus-1.0.2.jar)
- [okhttp-3.12.13.jar](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp/3.12.13/okhttp-3.12.13.jar)
- [okio-1.15.0.jar](https://repo.maven.apache.org/maven2/com/squareup/okio/okio/1.15.0/okio-1.15.0.jar)

另需与本机 JNI 和唤醒模型配套的 **sherpa-onnx Java 绑定**，二选一。

- 将完整 Java 源文件放到 `private/src/com/k2fsa/sherpa/onnx/`。
- 将编好的、包含该包及其配套类的 JAR 放到 `private/deps/sherpa-onnx.jar`。

接口需与 [WakeService.java](../implementation/WakeService.java) 一致，包括 `FeatureConfig`、`KeywordSpotter`、`KeywordSpotterConfig`、`KeywordSpotterResult`、`OnlineModelConfig`、`OnlineStream` 和 `OnlineTransducerModelConfig`。按名称相同不足以保证兼容，请核对构造函数、配置字段和 JNI 版本。仅改名的 AAR 不能用作 JAR。

应用的四个清单组件在 `implementation/`，分别为 `MainActivity`、`WakeService`、`BootReceiver` 和 `CmdReceiver`。两个科大讯飞 JNI 声明类位于 `implementation/iflytek/`。预检报告这些文件缺失时，请先确认源码是否完整。

### 模型、声音与运行库

脚本逐项读取 `implementation/assets/`，缺少时才从 `private/assets/` 查找同一相对路径。只打包脚本列出的资源。以预检结果为准，通常要补齐以下文件。

| 相对 `private/assets/` 的路径 | 用途 |
| --- | --- |
| `models/kws/encoder.int8.onnx`、`models/kws/decoder.onnx`、`models/kws/joiner.int8.onnx`、`models/kws/tokens.txt` | 兼容的流式关键词检测模型与词表 |
| `keywords.txt` | 与词表匹配的唤醒词配置 |
| `wake-wozai48.pcm`、`music-error48.pcm`、`ack48.pcm` | 本机提示，48 kHz 双声道 16 位小端裸 PCM |
| `alarm_dawn.wav`、`alarm_glass.wav`、`alarm_birds.wav`、`alarm_pulse.wav` | 四种闹钟铃声，每个文件不超过 192,000 字节 |
| `trust-ca.pem` | 受信任的 CA 根证书集合，只包含公开证书 |

将五个配套的 32 位 ARM 动态库放进 `private/lib/armeabi-v7a/`。脚本检查 ELF 类型和架构，未自动编译原生库。

```text
liba1vad.so
liba1flac.so
libfeshim.so
libonnxruntime.so
libsherpa-onnx-jni.so
```

## 3. 构建并自行签名

```bash
bash tools/build.sh --check
bash tools/build.sh
```

构建依次完成 Java 编译、D8 单 DEX 转换、资源及动态库打包、对齐和归档检查。仅在全部成功后更新 `build/dingdong-a1-unsigned.apk`。失败时请勿把上次留下的产物当成本次构建结果。预检不验证模型效果或设备运行时兼容性。

用自己的签名库签名。将 `A1_KEYSTORE` 和 `A1_ALIAS` 分别设成仓库外签名库路径和别名，交互输入密码。Android 4.4 需要 v1 签名。

```bash
SDK="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
BT="$SDK/build-tools/${BUILD_TOOLS_VERSION:-31.0.0}"
"$BT/apksigner" sign --min-sdk-version 19 --v1-signing-enabled true \
  --ks "$A1_KEYSTORE" --ks-key-alias "$A1_ALIAS" \
  --out build/dingdong-a1.apk build/dingdong-a1-unsigned.apk
"$BT/apksigner" verify --verbose --print-certs --min-sdk-version 19 build/dingdong-a1.apk
```

覆盖已有安装时必须匹配原应用签名。自行新建的签名通常无法覆盖他人发布的包，请先核对证书并备份，避免卸载后丢失数据。不要把签名库、密码、私有资源或未核实分发权的二进制文件提交到公开仓库。

## 4. 设备运行前提

A1 还需匹配的原厂音频驱动、`vauc_jni` 和 `vkeylis_jni`、本机音频服务、按键和配网辅助程序，以及本机配置初始化。构建过程不会连接音箱、修改分区、烧录固件或生成设备凭据。首次部署请先核实硬件和配套环境。
