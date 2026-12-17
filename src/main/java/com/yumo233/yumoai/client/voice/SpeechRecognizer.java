package com.yumo233.yumoai.client.voice;

/** 语音转文字引擎的最小接口。生产实现是 SenseVoice ONNX，测试里可以换成桩。 */
public interface SpeechRecognizer extends AutoCloseable {

    /** 传入 16 kHz 单声道 [-1,1] 采样，返回识别文本（可能为空串）。 */
    String transcribe(float[] samples16k) throws Exception;

    @Override
    default void close() {
    }
}
