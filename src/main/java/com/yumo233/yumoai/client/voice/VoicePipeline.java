package com.yumo233.yumoai.client.voice;

import java.io.EOFException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 将语音分段转成文字，合并后做一次 L0 纠错。 */
public final class VoicePipeline {

    /** 至少 0.2 秒（16 kHz 下 3200 个采样）才送识别。 */
    public static final int MIN_SAMPLES = 3200;
    static final int MAX_SEGMENT_SECONDS = 12;

    /** 处理结果：ok=true 时 text 是纠正后的文本；ok=false 时 error 是给玩家看的中文提示。 */
    public record Result(boolean ok, String text, String error) {
    }

    private VoicePipeline() {
    }

    public static Result process(float[] samples16k, SpeechRecognizer recognizer, L0Corrector corrector) {
        if (samples16k == null || samples16k.length < MIN_SAMPLES) {
            return tooShort();
        }
        if (recognizer == null) {
            return failure("语音识别引擎还没准备好，请稍后再试。");
        }
        try {
            return complete(transcribe(samples16k, recognizer), corrector);
        } catch (Exception | LinkageError e) {
            return processingFailure(e);
        }
    }

    /** 每次读取一段 PCM，取消时调用方会丢弃整个结果。 */
    static Result processRecording(FileChannel pcm, float rate, Supplier<SpeechRecognizer> loadRecognizer,
            Supplier<L0Corrector> loadCorrector, BooleanSupplier cancelled) {
        try {
            long framesLeft = pcm.size() / AudioCapture.SAMPLE_BYTES;
            long minFrames = (long) Math.ceil(MIN_SAMPLES * (rate / (double) AudioCapture.TARGET_RATE));
            if (framesLeft < minFrames) {
                return tooShort();
            }
            if (cancelled.getAsBoolean()) {
                return null;
            }
            SpeechRecognizer recognizer = loadRecognizer.get();
            if (recognizer == null) {
                return failure("语音识别引擎还没准备好，请稍后再试。");
            }
            pcm.position(0);
            int maxFrames = (int) (rate * MAX_SEGMENT_SECONDS);
            long segmentsLeft = Math.ceilDiv(framesLeft, maxFrames);
            StringBuilder combined = new StringBuilder();
            while (segmentsLeft > 0) {
                if (cancelled.getAsBoolean()) {
                    return null;
                }
                // 均分以免产生过短的最后一段，每段仍有固定上限。
                int frames = (int) Math.ceilDiv(framesLeft, segmentsLeft);
                ByteBuffer segment = ByteBuffer.allocate(frames * AudioCapture.SAMPLE_BYTES);
                while (segment.hasRemaining()) {
                    if (pcm.read(segment) < 0) {
                        throw new EOFException("录音数据意外中断。");
                    }
                }
                if (cancelled.getAsBoolean()) {
                    return null;
                }
                append(combined, transcribe(AudioCapture.toFloat16k(segment.array(), rate), recognizer));
                framesLeft -= frames;
                segmentsLeft--;
            }
            if (cancelled.getAsBoolean()) {
                return null;
            }
            return complete(combined.toString(), combined.isEmpty() ? null : loadCorrector.get());
        } catch (Exception | LinkageError e) {
            return processingFailure(e);
        }
    }

    static String transcribe(float[] samples, SpeechRecognizer recognizer) throws Exception {
        String raw = recognizer.transcribe(samples);
        return raw == null ? "" : raw.strip();
    }

    private static void append(StringBuilder combined, String text) {
        if (text.isEmpty()) {
            return;
        }
        if (!combined.isEmpty()) {
            char last = combined.charAt(combined.length() - 1);
            if ((asciiWord(last) || ".,!?;:".indexOf(last) >= 0) && asciiWord(text.charAt(0))) {
                combined.append(' ');
            }
        }
        combined.append(text);
    }

    private static boolean asciiWord(char ch) {
        return ch <= 127 && Character.isLetterOrDigit(ch);
    }

    static Result complete(String text, L0Corrector corrector) {
        if (text.isEmpty()) {
            return noSpeech();
        }
        String corrected = corrector == null ? text : corrector.correct(text);
        return new Result(true, corrected == null || corrected.isBlank() ? text : corrected.strip(), "");
    }

    static Result noSpeech() {
        return failure("没听清，再点麦克风试一次。");
    }

    static Result tooShort() {
        return failure("没听清（录音太短）。点麦克风开始，说完后再点一次。");
    }

    static Result processingFailure(Throwable t) {
        String msg = t.getMessage();
        return failure("语音识别失败：" + (msg == null || msg.isBlank() ? t.getClass().getSimpleName() : msg));
    }

    static Result failure(String message) {
        return new Result(false, "", message);
    }
}
