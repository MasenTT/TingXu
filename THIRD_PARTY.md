# 组件与来源

- sherpa-onnx v1.13.8，C API，Android aarch64 和 macOS arm64 预编译库。项目为 https://github.com/k2-fsa/sherpa-onnx ，Apache 2.0。
- ONNX Runtime 随上述运行库提供，MIT。说明见 vendor/onnxruntime-LICENSE。
- SenseVoice 模型及 zh.wav 来自 sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09。该包的原 README 指向 https://huggingface.co/ASLP-lab/WSYue-ASR/tree/main/sensevoice_small_yue 。
- Pyannote segmentation 3.0 INT8。见 vendor/pyannote-LICENSE 和 https://huggingface.co/pyannote/segmentation-3.0 。
- 3D-Speaker 模型来自 https://www.modelscope.cn/models/iic/speech_eres2net_base_sv_zh-cn_3dspeaker_16k ，512 维。来源由模型元数据核对。
- Silero VAD v6 来自 faster-whisper 1.2.1，模型接口调整脚本随附。https://github.com/snakers4/silero-vad ，https://github.com/SYSTRAN/faster-whisper 。
- Kotlin stdlib 1.9.23，Apache 2.0。Android NDK libc++ 版本 28.2.13676358，相关公告见 NDK 发行包的 NOTICE.toolchain。构建工具不随源码包分发。
