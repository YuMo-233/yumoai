package com.yumo233.yumoai.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 引擎与模型路径的唯一解析处。
 *
 * <p>以前 {@link YumoAiRuntime}、{@code HardwareProbe}、{@code YumoAiCommands} 各拼各的路径，
 * 改一个默认目录要改好几处；现在全部从这里取。这里只有纯路径计算 + 文件探测，
 * 不引用任何 Minecraft / NeoForge 类型，单测可以直接跑。</p>
 *
 * <p>引擎根目录的解析优先级（见 {@link #inspect}）：</p>
 * <ol>
 *   <li>环境变量 {@value #ENV_HOME}（开发与自动化验收的逃生口）</li>
 *   <li>配置 {@code engine.dir}</li>
 *   <li>默认 {@value #DEFAULT_DIR}</li>
 * </ol>
 *
 * <p>相对值一律相对游戏目录解析（{@code ..} 也可以，多个实例可以共用一份引擎），
 * 绝对路径原样使用。路径非法、目录不存在、文件缺失都只体现在 {@link Layout#missing()} 里，
 * 不抛异常。</p>
 */
public final class EnginePaths {

    /** 引擎根目录的环境变量名。 */
    public static final String ENV_HOME = "YUMOAI_AI_HOME";

    /** 默认引擎目录名（相对游戏目录）。 */
    public static final String DEFAULT_DIR = "yumoai-ai";

    /** 引擎可执行文件名（固定，不单独配置）。 */
    public static final String ENGINE_EXE = "llama-server.exe";

    static final String FUNCTION_GEMMA_MODEL = "functiongemma-270m-it.gguf";

    /** 缺什么。{@link #NONE} 表示目录、引擎、模型都在。 */
    public enum Missing {
        /** 都齐了。 */
        NONE,
        /** 引擎根目录不存在。 */
        HOME_DIR,
        /** 根目录在，但 {@code bin/llama-server.exe} 不在。 */
        ENGINE_EXE,
        /** {@code models/} 目录不存在。 */
        MODELS_DIR,
        /** {@code models/} 在，但要加载的 {@code .gguf} 找不到。 */
        MODEL_FILE
    }

    /**
     * 一次路径解析的结果快照。
     *
     * @param home      引擎根目录（绝对、已 normalize）
     * @param exe       引擎可执行文件
     * @param modelsDir {@code models/} 目录
     * @param model     这次要加载的模型；一个都找不到时是 {@code null}
     * @param missing   缺的东西
     * @param detail    缺模型时是配置里写的那个名字，方便提示玩家；其余为空串
     */
    public record Layout(Path home, Path exe, Path modelsDir, Path model, Missing missing, String detail) {

        /** 目录、引擎、模型是否都齐了。 */
        public boolean ok() {
            return missing == Missing.NONE;
        }
    }

    private EnginePaths() {
    }

    // ------------------------------------------------------------------ 路径解析（纯函数）

    /**
     * 引擎根目录。
     *
     * @param gameDir       游戏目录（相对路径的基准；{@code null} 时用当前工作目录）
     * @param configuredDir 配置里的 {@code engine.dir}，空 / 空白按默认
     * @param envHome       环境变量 {@value #ENV_HOME}，非空时最高优先
     * @return 绝对、normalize 过的路径
     */
    public static Path resolveHome(Path gameDir, String configuredDir, String envHome) {
        Path base = baseDir(gameDir);
        String env = trimToNull(envHome);
        if (env != null) {
            return anchor(base, env);
        }
        String dir = trimToNull(configuredDir);
        return anchor(base, dir == null ? DEFAULT_DIR : dir);
    }

    /** 引擎可执行文件：{@code <home>/bin/llama-server.exe}。 */
    public static Path resolveExe(Path home) {
        return home.resolve("bin").resolve(ENGINE_EXE);
    }

    /** 模型目录：{@code <home>/models}。 */
    public static Path resolveModelsDir(Path home) {
        return home.resolve("models");
    }

    /**
     * 这次要加载的模型文件。
     *
     * <ul>
     *   <li>留空时按名字排序选第一个聊天模型，跳过专用 FunctionGemma。没有则返回 {@code null}</li>
     *   <li>绝对路径 → 原样用（{@code D:\models\x.gguf}）</li>
     *   <li>带分隔符的相对路径 → 相对引擎根目录解析（{@code ..} 可以跨出去）</li>
     *   <li>纯文件名 → {@code models/} 下找；大小写对不上时兜底成磁盘上真实的那个</li>
     * </ul>
     *
     * @return 模型路径；找不到时返回 {@code null}（不抛异常）
     */
    public static Path resolveModel(Path home, String modelFile) {
        Path models = resolveModelsDir(home);
        String raw = trimToNull(modelFile);
        if (raw == null) {
            return listModels(models).stream()
                    .filter(name -> !FUNCTION_GEMMA_MODEL.equalsIgnoreCase(name))
                    .findFirst()
                    .map(models::resolve)
                    .orElse(null);
        }
        Path given;
        try {
            given = Paths.get(raw);
        } catch (InvalidPathException e) {
            return null;
        }
        if (given.isAbsolute()) {
            return given.normalize();
        }
        if (hasSeparator(raw)) {
            return home.resolve(given).normalize();
        }
        Path direct = models.resolve(given);
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        // 纯文件名：大小写不敏感兜底，找到就返回磁盘上真实的写法。
        String want = raw.toLowerCase(Locale.ROOT);
        for (String name : listModels(models)) {
            if (name.toLowerCase(Locale.ROOT).equals(want)) {
                return models.resolve(name);
            }
        }
        return direct;
    }

    /**
     * 视觉投影文件（mmproj）的路径；没配返回 {@code null}。
     *
     * <ul>
     *   <li>绝对路径 → 原样用</li>
     *   <li>带分隔符的相对路径 → 相对引擎根目录解析（{@code ..} 可以跨出去）</li>
     *   <li>纯文件名 → 先找 {@code models/}，大小写对不上时兜底成磁盘上真实的那个；再找引擎根目录</li>
     * </ul>
     */
    public static Path resolveMmproj(Path home, String mmprojFile) {
        String raw = trimToNull(mmprojFile);
        if (raw == null) {
            return null;
        }
        Path given;
        try {
            given = Paths.get(raw);
        } catch (InvalidPathException e) {
            return null;
        }
        if (given.isAbsolute()) {
            return given.normalize();
        }
        if (hasSeparator(raw)) {
            return home.resolve(given).normalize();
        }
        Path models = resolveModelsDir(home);
        Path direct = models.resolve(given);
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        // 纯文件名：先按大小写不敏感在 models/ 里找（mmproj 不一定叫 .gguf）。
        String want = raw.toLowerCase(Locale.ROOT);
        if (Files.isDirectory(models)) {
            try (var stream = Files.list(models)) {
                Optional<Path> hit = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).equals(want))
                        .findFirst();
                if (hit.isPresent()) {
                    return hit.get();
                }
            } catch (IOException ignored) {
                // 读不了目录就按原路径返回，启动时由引擎自己报错。
            }
        }
        Path inHome = home.resolve(given);
        if (Files.isRegularFile(inHome)) {
            return inHome;
        }
        return direct;
    }

    /** 只列出语言模型，配套的 mmproj 由独立设置项加载。 */
    public static List<String> listModels(Path modelsDir) {
        List<String> out = new ArrayList<>();
        if (modelsDir == null || !Files.isDirectory(modelsDir)) {
            return out;
        }
        try (var stream = Files.list(modelsDir)) {
            stream.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".gguf"))
                    .filter(n -> !n.toLowerCase(Locale.ROOT).startsWith("mmproj"))
                    .sorted(Comparator.naturalOrder())
                    .forEach(out::add);
        } catch (IOException | RuntimeException ignored) {
            // 读不了就当没有模型；上层用 Missing 报告原因，不往玩家脸上甩异常。
        }
        return out;
    }

    /**
     * 一次性把目录、引擎、模型都探一遍。
     *
     * <p>不抛异常：缺什么看 {@link Layout#missing()}，路径长什么样看 layout 里的各个字段。</p>
     */
    public static Layout inspect(Path gameDir, String configuredDir, String envHome, String modelFile) {
        Path home = resolveHome(gameDir, configuredDir, envHome);
        Path exe = resolveExe(home);
        Path models = resolveModelsDir(home);
        Path model = resolveModel(home, modelFile);
        Missing missing;
        String detail = "";
        if (!Files.isDirectory(home)) {
            missing = Missing.HOME_DIR;
        } else if (!Files.isRegularFile(exe)) {
            missing = Missing.ENGINE_EXE;
        } else if (!Files.isDirectory(models)) {
            missing = Missing.MODELS_DIR;
        } else if (model == null || !Files.isRegularFile(model)) {
            missing = Missing.MODEL_FILE;
            detail = trimToNull(modelFile) == null ? "" : modelFile.trim();
        } else {
            missing = Missing.NONE;
        }
        return new Layout(home, exe, models, model, missing, detail);
    }

    // ------------------------------------------------------------------ 小工具

    private static Path baseDir(Path gameDir) {
        if (gameDir == null) {
            return Paths.get("").toAbsolutePath().normalize();
        }
        return gameDir.toAbsolutePath().normalize();
    }

    /** 相对值相对 base 解析，绝对路径原样；非法路径退回默认目录，绝不抛。 */
    private static Path anchor(Path base, String raw) {
        try {
            Path p = Paths.get(raw);
            return (p.isAbsolute() ? p : base.resolve(p)).normalize();
        } catch (InvalidPathException e) {
            return base.resolve(DEFAULT_DIR);
        }
    }

    private static boolean hasSeparator(String s) {
        return s.indexOf('/') >= 0 || s.indexOf('\\') >= 0;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
