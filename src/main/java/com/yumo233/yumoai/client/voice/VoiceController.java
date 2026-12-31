package com.yumo233.yumoai.client.voice;

import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.core.EnginePaths;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.loading.FMLPaths;

/** 面板麦克风的录音和识别状态，所有界面回调都在客户端线程执行。 */
public final class VoiceController {

    public enum State { IDLE, RECORDING, TRANSCRIBING }

    private static final ExecutorService CAPTURE_EXECUTOR = worker("yumoai-voice-capture");
    private static final ExecutorService ASR_EXECUTOR = worker("yumoai-voice-asr");

    // current 和 Session.state 由客户端线程独占。识别器和纠错器只在识别线程上使用。
    private static Session current;
    private static SpeechRecognizer recognizer;
    private static L0Corrector corrector;

    private VoiceController() {
    }

    public static State state() {
        return current == null ? State.IDLE : current.state;
    }

    /** 客户端线程读取最近 20 毫秒的归一化音量，用于绘制波形。 */
    public static float latestLevel() {
        return state() == State.RECORDING ? current.capture.latestLevel() : 0f;
    }

    /**
     * 从客户端线程调用。第一次点按存下本次的回调，第二次点按结束录音。
     * 点按时同步通知状态，录音和识别结果在后台处理后回到客户端线程。
     */
    public static void toggle(Consumer<State> onState, Consumer<VoicePipeline.Result> onResult) {
        toggle(onState, null, onResult);
    }

    /**
     * 逐段回调在客户端线程依次触发，录音中的停顿和停录后的尾段都走 onSegment。
     * onFinished 在状态回到 IDLE 后触发，成功时不附带文字。
     * 第二次点按沿用第一次点按注册的回调。
     */
    public static void toggle(Consumer<State> onState, Consumer<VoicePipeline.Result> onSegment,
            Consumer<VoicePipeline.Result> onFinished) {
        toggle(onState, null, onSegment, onFinished);
    }

    /**
     * 逐段模式下，onPreview 收到当前未定稿句子的全文，可传 null 关闭预览。
     * onSegment 替换该句的预览。若该句预览过但未识别出定稿，成功的空文本表示清除预览。
     * 客户端线程按序接收回调，第二次点按沿用第一次注册的回调。
     */
    public static void toggle(Consumer<State> onState, Consumer<String> onPreview,
            Consumer<VoicePipeline.Result> onSegment, Consumer<VoicePipeline.Result> onFinished) {
        switch (state()) {
            case IDLE -> {
                Session session = new Session(Minecraft.getInstance(), onState, onPreview, onSegment, onFinished);
                current = session;
                CAPTURE_EXECUTOR.execute(() -> record(session));
                session.onState.accept(session.state);
            }
            case RECORDING -> {
                current.state = State.TRANSCRIBING;
                current.capture.stop();
                current.onState.accept(current.state);
            }
            case TRANSCRIBING -> { }
        }
    }

    /** 从客户端线程取消本次录音和识别，已排队的回调也会失效。 */
    public static void cancel() {
        Session session = current;
        if (session == null) {
            return;
        }
        current = null;
        session.cancelled = true;
        session.capture.cancel();
        StreamingVoiceRecording live = session.live;
        if (live != null) {
            live.cancel();
            session.clientSlot.release();
        } else if (session.onSegment == null) {
            CAPTURE_EXECUTOR.execute(() -> closeRecording(session.pendingPcm.getAndSet(null)));
        }
    }

    private static void record(Session session) {
        if (session.cancelled) {
            return;
        }
        FileChannel pcm = null;
        VoicePipeline.Result failure = null;
        try {
            Path dir = checkedModelDir();
            if (session.onSegment != null) {
                recordLive(session, dir);
            } else {
                pcm = AudioCapture.openTemporaryPcm();
                float rate = session.capture.record(pcm);
                if (!session.cancelled) {
                    session.pendingPcm.set(pcm);
                    pcm = null;
                    ASR_EXECUTOR.execute(() -> transcribe(session, dir, rate));
                }
            }
        } catch (IOException e) {
            failure = VoicePipeline.failure("暂存录音失败，请检查系统临时目录或磁盘空间。");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = VoicePipeline.failure("录音中断了，再点麦克风试一次。");
        } catch (RuntimeException | LinkageError e) {
            String message = e.getMessage();
            failure = VoicePipeline.failure(message == null || message.isBlank()
                    ? "录音失败，再点麦克风试一次。" : message);
        } finally {
            closeRecording(pcm);
            if (session.live != null) {
                session.live.endCapture(failure);
            } else if (failure != null) {
                finish(session, failure);
            }
        }
    }

    private static void recordLive(Session session, Path dir) throws IOException, InterruptedException {
        StreamingVoiceRecording live = new StreamingVoiceRecording(session.onPreview != null);
        session.live = live;
        if (session.cancelled) {
            live.cancel();
        }
        ASR_EXECUTOR.execute(() -> transcribeLive(session, dir, live));
        session.capture.record(live::accept);
        live.flush();
    }

    private static void transcribeLive(Session session, Path dir, StreamingVoiceRecording live) {
        VoicePipeline.Result result;
        try (live) {
            result = live.transcribe(() -> recognizer(dir), VoiceController::corrector,
                    session.onPreview == null ? null : text -> deliverPreview(session, text),
                    segment -> deliverSegment(session, segment));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result = VoicePipeline.failure("语音识别中断了，再点麦克风试一次。");
        } catch (Exception | LinkageError e) {
            result = VoicePipeline.processingFailure(e);
        } finally {
            session.capture.cancel();
        }
        if (result != null) {
            finish(session, result);
        }
    }

    private static void deliverPreview(Session session, String text) {
        if (session.cancelled) {
            return;
        }
        AtomicReference<String> slot = session.previewSlot;
        if (slot.getAndSet(text) == null) {
            session.client.execute(() -> {
                String preview = slot.getAndSet(null);
                if (preview != null && current == session && session.state == State.RECORDING) {
                    session.onPreview.accept(preview);
                }
            });
        }
    }

    private static void deliverSegment(Session session, VoicePipeline.Result result) {
        if (session.onPreview != null) {
            // 让排队的预览失效，新句的预览使用新的位置并排在定稿回调之后。
            session.previewSlot.set(null);
            session.previewSlot = new AtomicReference<>();
        }
        // 客户端线程忙时最多有一条段回调排队，磁盘继续接收录音。
        session.clientSlot.acquireUninterruptibly();
        if (session.cancelled) {
            session.clientSlot.release();
            return;
        }
        session.client.execute(() -> {
            try {
                if (current == session) {
                    session.onSegment.accept(result);
                }
            } finally {
                session.clientSlot.release();
            }
        });
    }

    private static void transcribe(Session session, Path dir, float rate) {
        VoicePipeline.Result result;
        try (FileChannel pcm = session.pendingPcm.getAndSet(null)) {
            if (pcm == null || session.cancelled) {
                return;
            }
            result = VoicePipeline.processRecording(pcm, rate, () -> recognizer(dir),
                    VoiceController::corrector, () -> session.cancelled);
        } catch (IOException e) {
            result = VoicePipeline.processingFailure(e);
        }
        if (result != null) {
            finish(session, result);
        }
    }

    private static void finish(Session session, VoicePipeline.Result result) {
        if (session.cancelled) {
            return;
        }
        session.client.execute(() -> {
            if (current != session) {
                return;
            }
            session.state = State.IDLE;
            session.onState.accept(State.IDLE);
            if (current == session) {
                current = null;
                session.onFinished.accept(result);
            }
        });
    }

    private static Path checkedModelDir() {
        if (!YumoAiConfig.voiceEnabled()) {
            throw new IllegalStateException("语音识别在配置里关了，请在 config/yumoai-client.toml 里启用 voice.enabled。");
        }
        Path dir;
        try {
            Path home = EnginePaths.resolveHome(
                    FMLPaths.GAMEDIR.get(),
                    YumoAiConfig.engineDir(),
                    System.getenv(EnginePaths.ENV_HOME));
            dir = VoicePaths.resolveModelDir(home, YumoAiConfig.voiceModelDir());
        } catch (RuntimeException e) {
            throw new IllegalStateException("现在拿不到游戏目录，用不了语音识别。", e);
        }
        if (VoicePaths.findModelFile(dir) == null || !Files.isRegularFile(dir.resolve(VoicePaths.TOKENS_FILE))) {
            throw new IllegalStateException(VoicePaths.missingModelHint(dir));
        }
        return dir;
    }

    private static SpeechRecognizer recognizer(Path dir) {
        if (recognizer == null) {
            recognizer = SenseVoiceOnnx.open(dir, YumoAiConfig.voiceThreads());
        }
        return recognizer;
    }

    private static L0Corrector corrector() {
        if (corrector == null) {
            Path lexiconDir = null;
            try {
                lexiconDir = VoicePaths.resolveLexiconDir(FMLPaths.CONFIGDIR.get());
                VoiceLexicon.ensureDefaultFiles(lexiconDir);
            } catch (IOException | RuntimeException ignored) {
            }
            VoiceLexicon lexicon;
            try {
                lexicon = VoiceLexicon.load(lexiconDir);
            } catch (IOException | RuntimeException e) {
                lexicon = VoiceLexicon.builtin();
            }
            corrector = new L0Corrector(PinyinTable.loadDefault(), lexicon);
        }
        return corrector;
    }

    private static void closeRecording(FileChannel pcm) {
        if (pcm != null) {
            try {
                pcm.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static ExecutorService worker(String name) {
        return Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private static final class Session {
        final AudioCapture capture = new AudioCapture();
        final AtomicReference<FileChannel> pendingPcm = new AtomicReference<>();
        final Semaphore clientSlot = new Semaphore(1);
        final Executor client;
        final Consumer<State> onState;
        final Consumer<String> onPreview;
        final Consumer<VoicePipeline.Result> onSegment;
        final Consumer<VoicePipeline.Result> onFinished;
        // 只有识别线程会更换位置，客户端线程只读取排队任务捕获的位置。
        AtomicReference<String> previewSlot = new AtomicReference<>();
        State state = State.RECORDING;
        volatile boolean cancelled;
        volatile StreamingVoiceRecording live;

        Session(Executor client, Consumer<State> onState, Consumer<String> onPreview,
                Consumer<VoicePipeline.Result> onSegment, Consumer<VoicePipeline.Result> onFinished) {
            this.client = client;
            this.onState = onState;
            this.onPreview = onPreview;
            this.onSegment = onSegment;
            this.onFinished = onFinished;
        }
    }
}
