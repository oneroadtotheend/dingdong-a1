# 第三方组件

MIT 许可适用于本仓库的原创部分。第三方文件保留原作者声明，外部模型、平台服务、设备固件及其商标的权利归各自权利人所有。

| 组件 | 使用方式 |
| --- | --- |
| [dr_flac.h](implementation/native/dr_flac.h) | 内置 FLAC 解码头文件，许可原文见文件末尾。 |
| [Concentus](https://github.com/lostromb/concentus) | 外部 Opus 依赖，保留[版权与许可声明](implementation/assets/third-party-notices.txt)。 |
| [OkHttp](https://github.com/square/okhttp) 和 [Okio](https://github.com/square/okio) | 构建时自行提供的网络依赖。版本和摘要见构建脚本。 |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 与 ONNX Runtime | 需准备与本机匹配的接口、运行库与模型。模型授权单独核对。 |
| 原厂语音引擎及系统音频组件 | 仓库提供接口和调用代码。系统库、引擎和词表由设备侧提供。 |
| [xiaozhi-esp32](https://github.com/78/xiaozhi-esp32) | 语音交互与通信协议参考。云端服务须自行绑定。 |

发布二进制包前，需核对实际使用的每个依赖和资源的授权，保留所需声明。
