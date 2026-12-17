package com.yumo233.yumoai.core;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;

import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;
import net.minecraft.client.Minecraft;

/**
 * 引擎运行期的公共工具：HTTP 客户端单例与全局锁、端口探测、线程数估算、日志尾、错误文案、JSON 转义、客户端线程切换、引擎日志路径。
 */
final class RuntimeLog {
    private static final Object LOCK = new Object();

    /** 引擎日志最多回看这么多行，拼给玩家看。 */
    private static final int LOG_TAIL_LINES = 6;

    private static volatile HttpClient http;

    static HttpClient http() {
        HttpClient c = http;
        if (c == null) {
            synchronized (LOCK) {
                if (http == null) {
                    http = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(2))
                            .version(HttpClient.Version.HTTP_1_1)
                            .build();
                }
                c = http;
            }
        }
        return c;
    }

    /** 从首选端口往上试 4 个。 */
    static int pickPort() {
        int base = YumoAiConfig.enginePort();
        for (int i = 0; i < 4; i++) {
            int p = base + i;
            try (ServerSocket socket = new ServerSocket(p)) {
                socket.setReuseAddress(true);
                return p;
            } catch (IOException ignored) {
                // 被占了，试下一个。
            }
        }
        YumoAiMod.LOGGER.warn("[yumoai-ai] 端口 {}~{} 都被占用，仍然用 {}", base, base + 3, base);
        return base;
    }

    /** 物理核数估算：逻辑核数的一半，至少 1。 */
    static int workerThreads() {
        int logical = Runtime.getRuntime().availableProcessors();
        return Math.max(1, logical / 2);
    }

    /** 读日志最后几行，拼进报错里给人看。 */
    public static String tail(Path logFile) {
        try {
            List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - LOG_TAIL_LINES);
            StringBuilder sb = new StringBuilder();
            for (String s : lines.subList(from, lines.size())) {
                sb.append(s).append('\n');
            }
            return sb.length() == 0 ? "" : "\n日志最后几行：\n" + sb;
        } catch (IOException e) {
            return "";
        }
    }

    public static String brief(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.isBlank()) {
            return t.getClass().getSimpleName();
        }
        return shorten(m);
    }

    static String shorten(String s) {
        if (s == null) {
            return "";
        }
        String one = s.replace('\n', ' ').replace('\r', ' ').trim();
        return one.length() > 200 ? one.substring(0, 200) + "…" : one;
    }

    /** 转义成 JSON 字符串，用于拼 /v1/messages 的请求体。 */
    public static String quote(String s) {
        if (s == null) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    static void onClient(Runnable r) {
        if (r == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        mc.execute(r);
    }

    /** 把一行日志追加进引擎日志文件（引擎自己也会写，这是给配置页之类的记录留的入口）。 */
    public static void appendLog(Path logFile, String line) {
        try {
            Files.writeString(logFile, line + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 日志写不进就算了，别影响对话。
        }
    }

    /** 引擎日志路径，给 /yumoai status 和排障用。 */
    public static Path logFile() {
        return EngineHome.home().resolve("logs").resolve("llama-server.log");
    }

    /** 全局互斥锁：懒加载 http、共享密钥、模型身份缓存共用同一把锁。 */
    static Object lock() {
        return LOCK;
    }
}
