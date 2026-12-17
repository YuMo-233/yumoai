package com.yumo233.yumoai.client.voice;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * L0 本地纠错词库。
 *
 * <p>内置资源在 jar 里（{@code assets/yumoai/voice/lexicon/}），玩家可以在
 * {@code config/yumoai-ai/voice-lexicon/} 里放同名文件<b>覆盖</b>内置词库，
 * 或者放别的 {@code *.txt} 文件<b>追加</b>。每行一个词；{@code #} 开头是注释；
 * {@code 错词=>正确词} 是定向替换规则。</p>
 */
public final class VoiceLexicon {

    public static final String RESOURCE_DIR = "/assets/yumoai/voice/lexicon/";
    public static final List<String> BUILTIN_FILES = List.of("minecraft.txt", "yumoai.txt");
    public static final String RULE_SEPARATOR = "=>";

    /** 定向替换规则：语音里出现 wrong 就换成 right。 */
    public record Rule(String wrong, String right) {
    }

    private final List<String> words;
    private final List<Rule> rules;

    private VoiceLexicon(List<String> words, List<Rule> rules) {
        this.words = List.copyOf(words);
        this.rules = List.copyOf(rules);
    }

    public List<String> words() {
        return words;
    }

    public List<Rule> rules() {
        return rules;
    }

    /** 打开 jar 里的内置词库文件，不存在返回 null。 */
    public static InputStream openBuiltin(String name) {
        return VoiceLexicon.class.getResourceAsStream(RESOURCE_DIR + name);
    }

    public static VoiceLexicon load(Path diskDir) throws IOException {
        return load(diskDir, VoiceLexicon::openBuiltin);
    }

    /** 只用 jar 内置词库；内置资源读取失败时退化为空词库，绝不抛。 */
    public static VoiceLexicon builtin() {
        try {
            return load(null, VoiceLexicon::openBuiltin);
        } catch (IOException e) {
            return new VoiceLexicon(List.of(), List.of());
        }
    }

    /**
     * @param diskDir       玩家词库目录，可为 null
     * @param builtinOpener 按文件名打开内置词库；测试里可注入内存数据
     */
    public static VoiceLexicon load(Path diskDir, Function<String, InputStream> builtinOpener) throws IOException {
        Set<String> words = new LinkedHashSet<>();
        Set<Rule> rules = new LinkedHashSet<>();
        Set<String> builtinNames = new LinkedHashSet<>();
        for (String name : BUILTIN_FILES) {
            builtinNames.add(name);
            Path disk = diskDir == null ? null : diskDir.resolve(name);
            if (disk != null && Files.isRegularFile(disk)) {
                // 同名文件覆盖内置词库：直接用磁盘内容，不再读 jar 里的那份。
                try (BufferedReader reader = Files.newBufferedReader(disk, StandardCharsets.UTF_8)) {
                    parse(reader, words, rules);
                }
                continue;
            }
            if (builtinOpener != null) {
                try (InputStream in = builtinOpener.apply(name)) {
                    if (in != null) {
                        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                            parse(reader, words, rules);
                        }
                    }
                }
            }
        }
        if (diskDir != null && Files.isDirectory(diskDir)) {
            List<Path> extras = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(diskDir, "*.txt")) {
                for (Path p : stream) {
                    String fileName = p.getFileName().toString();
                    if (!builtinNames.contains(fileName) && Files.isRegularFile(p)) {
                        extras.add(p);
                    }
                }
            }
            extras.sort(Comparator.comparing(p -> p.getFileName().toString()));
            for (Path p : extras) {
                try (BufferedReader reader = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
                    parse(reader, words, rules);
                }
            }
        }
        return new VoiceLexicon(new ArrayList<>(words), new ArrayList<>(rules));
    }

    /** 首次运行把内置词库写到玩家目录里，方便玩家照格式改；已存在的文件不动。 */
    public static int ensureDefaultFiles(Path diskDir) throws IOException {
        return ensureDefaultFiles(diskDir, VoiceLexicon::openBuiltin);
    }

    public static int ensureDefaultFiles(Path diskDir, Function<String, InputStream> builtinOpener) throws IOException {
        if (diskDir == null || builtinOpener == null) {
            return 0;
        }
        Files.createDirectories(diskDir);
        int written = 0;
        for (String name : BUILTIN_FILES) {
            Path target = diskDir.resolve(name);
            if (Files.exists(target)) {
                continue;
            }
            try (InputStream in = builtinOpener.apply(name)) {
                if (in == null) {
                    continue;
                }
                Files.copy(in, target);
                written++;
            }
        }
        return written;
    }

    private static void parse(BufferedReader reader, Set<String> words, Set<Rule> rules) throws IOException {
        String line;
        boolean first = true;
        while ((line = reader.readLine()) != null) {
            if (first && !line.isEmpty() && line.charAt(0) == '\uFEFF') {
                line = line.substring(1);
            }
            first = false;
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int idx = line.indexOf(RULE_SEPARATOR);
            if (idx >= 0) {
                String wrong = line.substring(0, idx).trim();
                String right = line.substring(idx + RULE_SEPARATOR.length()).trim();
                if (!wrong.isEmpty() && !right.isEmpty() && !wrong.equals(right)) {
                    rules.add(new Rule(wrong, right));
                }
            } else {
                words.add(line);
            }
        }
    }
}
