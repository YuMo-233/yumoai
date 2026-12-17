package com.yumo233.yumoai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 识别管线纯逻辑：用假识别器，不碰麦克风也不碰真模型。 */
class VoicePipelineTest {

    private static final float[] ENOUGH = new float[VoicePipeline.MIN_SAMPLES];

    private static L0Corrector corrector() {
        return new L0Corrector(PinyinTable.loadDefault(), VoiceLexicon.builtin());
    }

    @Test
    void pipelineFeedsRecognizerTextThroughL0() {
        SpeechRecognizer fake = samples -> "给我一颗下届之星";
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, fake, corrector());
        assertTrue(r.ok());
        assertEquals("给我一颗下界之星", r.text());
        assertEquals("", r.error());
    }

    @Test
    void tooShortAudioGivesChineseHint() {
        SpeechRecognizer fake = samples -> "不该被调用";
        VoicePipeline.Result r = VoicePipeline.process(new float[100], fake, corrector());
        assertFalse(r.ok());
        assertTrue(r.error().contains("录音太短"));
    }

    @Test
    void emptyTranscriptGivesRetryHint() {
        SpeechRecognizer fake = samples -> "   ";
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, fake, corrector());
        assertFalse(r.ok());
        assertTrue(r.error().contains("没听清"));
    }

    @Test
    void recognizerExceptionBecomesErrorResult() {
        SpeechRecognizer broken = samples -> {
            throw new IllegalStateException("模型文件坏了");
        };
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, broken, corrector());
        assertFalse(r.ok());
        assertTrue(r.error().contains("语音识别失败"));
        assertTrue(r.error().contains("模型文件坏了"));
    }

    @Test
    void nullRecognizerGivesHintWithoutThrowing() {
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, null, corrector());
        assertFalse(r.ok());
        assertTrue(r.error().contains("引擎"));
    }

    @Test
    void nullCorrectorPassesRawText() {
        SpeechRecognizer fake = samples -> "下届之星";
        VoicePipeline.Result r = VoicePipeline.process(ENOUGH, fake, null);
        assertTrue(r.ok());
        assertEquals("下届之星", r.text());
    }
}
