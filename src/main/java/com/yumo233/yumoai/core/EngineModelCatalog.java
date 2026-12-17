package com.yumo233.yumoai.core;

import java.nio.file.Path;
import java.util.List;

/**
 * 模型命名：启动路径指纹、模型文件名、发给引擎的别名、models 目录下的模型清单。
 */
final class EngineModelCatalog {
    /** 引擎启动依赖的路径指纹：模型和 mmproj 任一变化都要重启。 */
    static String launchStamp() {
        Path model = EngineHome.modelPath();
        Path mmproj = EngineHome.mmprojPath();
        return (model == null ? "" : model.toAbsolutePath().normalize().toString())
                + "|" + (mmproj == null ? "" : mmproj.toAbsolutePath().normalize().toString());
    }

    /**
     * 这次要用哪个模型（只给文件名 / 末段名字）。
     *
     * @return 模型名；一个都没有时返回空串
     */
    public static String resolveModelName() {
        Path p = EngineHome.modelPath();
        if (p == null || p.getFileName() == null) {
            return "";
        }
        return p.getFileName().toString();
    }

    /**
     * 发给引擎的模型别名（{@code -a} 参数），SDK 的 {@code .model(...)} 用同一个。
     *
     * <p>从模型文件名推出来，比写死一个名字靠谱：模型换了名字对不上，
     * llama-server 可能就会挑一个不认识的模型来回答。</p>
     */
    public static String modelAlias() {
        String name = resolveModelName();
        if (name.isEmpty()) {
            return "local-model";
        }
        String base = name;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        int dot = base.toLowerCase().lastIndexOf(".gguf");
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        StringBuilder sb = new StringBuilder();
        for (char c : base.toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            }
            if (sb.length() >= 48) {
                break;
            }
        }
        String out = sb.toString();
        return out.isEmpty() ? "local-model" : out;
    }

    /** 列出 {@code models/} 下所有 .gguf（解析规则见 {@link EnginePaths#listModels}）。 */
    public static List<String> listModels() {
        return EnginePaths.listModels(EngineHome.modelsDir());
    }
}
