package com.yumo233.yumoai.client.voice;

import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.core.EnginePaths;
import com.yumo233.yumoai.ui.YumoAiUi;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;

/**
 * 按住说话的总控：录音（渲染线程）→ 单线程后台识别 → L0 纠错 → 填入聊天输入框。
 *
 * <p>识别线程固定一个守护线程，模型按需加载后复用；模型缺失或加载失败只给中文提示，不崩不卡。</p>
 */
public final class VoiceController {

    private static final ExecutorService ASR_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "yumoai-voice-asr");
        t.setDaemon(true);
        return t;
    });

    private static AudioCapture capture;
    private static volatile boolean busy;
    private static SpeechRecognizer recognizer;
    private static L0Corrector corrector;

    private VoiceController() {
    }

    public static void onPress() {
        if (busy || capture != null) {
            return;
        }
        if (!YumoAiConfig.voiceEnabled()) {
            YumoAiUi.showVoiceMessage("语音识别在配置里关了：把 config/yumoai-client.toml 里的 voice.enabled 改成 true 再试。");
            return;
        }
        Path modelDir = modelDir();
        if (modelDir == null) {
            YumoAiUi.showVoiceMessage("现在拿不到游戏目录，用不了语音识别。");
            return;
        }
        if (VoicePaths.findModelFile(modelDir) == null
                || !Files.isRegularFile(modelDir.resolve(VoicePaths.TOKENS_FILE))) {
            YumoAiUi.showVoiceMessage(VoicePaths.missingModelHint(modelDir));
            return;
        }
        AudioCapture next = new AudioCapture();
        if (!next.start()) {
            YumoAiUi.showVoiceMessage(next.error());
            return;
        }
        capture = next;
        actionBar("正在听你说话…松开语音键结束");
    }

    public static void onRelease() {
        AudioCapture current = capture;
        if (current == null) {
            return;
        }
        capture = null;
        byte[] pcm = current.stop();
        float[] samples = AudioCapture.toFloat16k(pcm, current.sampleRateUsed());
        if (samples.length < VoicePipeline.MIN_SAMPLES) {
            actionBar("");
            YumoAiUi.showVoiceMessage("没听清（录音太短）。按住语音键说完一句话再松开。");
            return;
        }
        actionBar("正在识别语音…");
        busy = true;
        ASR_EXECUTOR.execute(() -> {
            try {
                SpeechRecognizer rec = recognizer();
                L0Corrector corr = corrector();
                VoicePipeline.Result result = VoicePipeline.process(samples, rec, corr);
                actionBarLater("");
                if (result.ok()) {
                    YumoAiUi.submitVoiceText(result.text());
                } else {
                    YumoAiUi.showVoiceMessage(result.error());
                }
            } catch (Throwable t) {
                actionBarLater("");
                YumoAiUi.showVoiceMessage("语音识别失败：" + describe(t));
            } finally {
                busy = false;
            }
        });
    }

    private static Path modelDir() {
        try {
            Path home = EnginePaths.resolveHome(
                    FMLPaths.GAMEDIR.get(),
                    YumoAiConfig.engineDir(),
                    System.getenv(EnginePaths.ENV_HOME));
            return VoicePaths.resolveModelDir(home, YumoAiConfig.voiceModelDir());
        } catch (Throwable t) {
            return null;
        }
    }

    private static synchronized SpeechRecognizer recognizer() {
        if (recognizer == null) {
            Path dir = modelDir();
            if (dir == null) {
                throw new IllegalStateException("现在拿不到游戏目录，用不了语音识别。");
            }
            recognizer = SenseVoiceOnnx.open(dir, YumoAiConfig.voiceThreads());
        }
        return recognizer;
    }

    private static synchronized L0Corrector corrector() {
        if (corrector == null) {
            Path lexiconDir = null;
            try {
                lexiconDir = VoicePaths.resolveLexiconDir(FMLPaths.CONFIGDIR.get());
                VoiceLexicon.ensureDefaultFiles(lexiconDir);
            } catch (Throwable ignored) {
            }
            VoiceLexicon lexicon;
            try {
                lexicon = VoiceLexicon.load(lexiconDir);
            } catch (Throwable t) {
                lexicon = VoiceLexicon.builtin();
            }
            corrector = new L0Corrector(PinyinTable.loadDefault(), lexicon);
        }
        return corrector;
    }

    /** 后台线程用：回到客户端线程再写动作栏。 */
    private static void actionBarLater(String text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.execute(() -> actionBar(text));
        }
    }

    private static void actionBar(String text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }
        try {
            mc.player.displayClientMessage(Component.literal(text == null ? "" : text), true);
        } catch (Throwable ignored) {
        }
    }

    private static String describe(Throwable t) {
        String msg = t.getMessage();
        return msg == null || msg.isBlank() ? t.getClass().getSimpleName() : msg;
    }
}
