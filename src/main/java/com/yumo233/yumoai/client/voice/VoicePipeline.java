package com.yumo233.yumoai.client.voice;

/** 一次语音输入的完整纯逻辑流程：采样 → 识别（可注入桩）→ L0 纠错 → 结果或中文提示。 */
public final class VoicePipeline {

    /** 至少 0.2 秒（16 kHz 下 3200 个采样）才送识别。 */
    public static final int MIN_SAMPLES = 3200;

    /** 处理结果：ok=true 时 text 是纠正后的文本；ok=false 时 error 是给玩家看的中文提示。 */
    public record Result(boolean ok, String text, String error) {
    }

    private VoicePipeline() {
    }

    public static Result process(float[] samples16k, SpeechRecognizer recognizer, L0Corrector corrector) {
        if (samples16k == null || samples16k.length < MIN_SAMPLES) {
            return new Result(false, "", "没听清（录音太短）。按住语音键说完一句话再松开。");
        }
        if (recognizer == null) {
            return new Result(false, "", "语音识别引擎还没准备好，请稍后再试。");
        }
        try {
            String raw = recognizer.transcribe(samples16k);
            String cleaned = raw == null ? "" : raw.trim();
            if (cleaned.isEmpty()) {
                return new Result(false, "", "没听清，再说一次试试（按住语音键说话，松开发送）。");
            }
            String corrected = corrector == null ? cleaned : corrector.correct(cleaned);
            if (corrected == null || corrected.isBlank()) {
                corrected = cleaned;
            }
            return new Result(true, corrected.trim(), "");
        } catch (Throwable t) {
            String msg = t.getMessage();
            if (msg == null || msg.isBlank()) {
                msg = t.getClass().getSimpleName();
            }
            return new Result(false, "", "语音识别失败：" + msg);
        }
    }
}
