package com.yumo233.yumoai.core;

import java.nio.file.Path;
import java.nio.file.Paths;

import com.yumo233.yumoai.config.YumoAiConfig;
import net.minecraft.client.Minecraft;

/**
 * 引擎目录与路径解析：根目录、引擎/模型/视觉投影路径、布局快照、页面解压目录。每次现算不缓存，改配置立刻生效。
 */
final class EngineHome {
    /**
     * 引擎根目录：环境变量 {@code YUMOAI_AI_HOME} &gt; 配置 {@code engine.dir} &gt; {@code <gameDir>/yumoai-ai}。
     *
     * <p>相对值相对游戏目录解析，支持 {@code ..}。所有解析都走 {@link EnginePaths}，
     * 别在这里自己拼路径。这里刻意不创建目录：目录不存在本身就是一种要报给玩家的错误
     * （否则永远都报不出「没找到引擎」了）。</p>
     *
     * @return 绝对、normalize 过的路径（不存在也会返回）
     */
    public static Path home() {
        return EnginePaths.resolveHome(gameDir(), YumoAiConfig.engineDir(), System.getenv(EnginePaths.ENV_HOME));
    }

    /** 游戏根目录。 */
    public static Path gameDir() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gameDirectory != null) {
            return mc.gameDirectory.toPath().toAbsolutePath().normalize();
        }
        return Paths.get(".").toAbsolutePath().normalize();
    }

    /** {@code models/} 目录。 */
    public static Path modelsDir() {
        return EnginePaths.resolveModelsDir(home());
    }

    /** 引擎可执行文件：{@code <home>/bin/llama-server.exe}。 */
    public static Path engineExe() {
        return EnginePaths.resolveExe(home());
    }

    /**
     * 一次路径快照：目录、引擎、模型缺什么，都在这。
     *
     * <p>每次现算，改配置立刻生效；缺文件不抛异常，看 {@link EnginePaths.Layout#missing()}。</p>
     */
    public static EnginePaths.Layout layout() {
        return EnginePaths.inspect(gameDir(), YumoAiConfig.engineDir(),
                System.getenv(EnginePaths.ENV_HOME), YumoAiConfig.engineModelFile());
    }

    /**
     * 这次实际要加载的模型文件。
     *
     * <p>解析规则看 {@link EnginePaths#resolveModel}：配置里可以是纯文件名、带分隔符的相对路径，
     * 也可以是绝对路径；留空取 {@code models/} 里按名字排序后的第一个 {@code .gguf}。</p>
     *
     * @return 模型路径；一个都找不到时返回 {@code null}
     */
    public static Path modelPath() {
        return EnginePaths.resolveModel(home(), YumoAiConfig.engineModelFile());
    }

    /** 这次的视觉投影文件（mmproj）路径；没配返回 {@code null}。 */
    public static Path mmprojPath() {
        return EnginePaths.resolveMmproj(home(), YumoAiConfig.engineMmproj());
    }

    /** 页面解压目标：{@code <gameDir>/apricity/yumoai/ai/}。 */
    public static Path pagesDir() {
        return gameDir().resolve("apricity").resolve("yumoai").resolve("ai");
    }
}
