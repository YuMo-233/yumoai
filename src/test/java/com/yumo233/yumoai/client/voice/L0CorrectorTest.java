package com.yumo233.yumoai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** L0 本地纠错：内置词库 + 拼音模糊 + 玩家词库覆盖/追加，全部纯 Java，不要麦克风也不要模型。 */
class L0CorrectorTest {

    private static L0Corrector builtinCorrector() {
        return new L0Corrector(PinyinTable.loadDefault(), VoiceLexicon.builtin());
    }

    @Test
    void homophoneFixesXiaJieZhiXing() {
        L0Corrector c = builtinCorrector();
        assertEquals("给我一颗下界之星", c.correct("给我一颗下届之星"));
        assertEquals("下界之星", c.correct("下届之星"));
    }

    @Test
    void nearHomophoneFixesLianRenToLieYanRen() {
        L0Corrector c = builtinCorrector();
        assertEquals("给我一根烈焰人棒", c.correct("给我一根恋人棒"));
        assertEquals("用烈焰人打他", c.correct("用恋人打他"));
    }

    @Test
    void commonSentencesAreNotOverCorrected() {
        L0Corrector c = builtinCorrector();
        String[] same = {
            "我的世界真好玩",
            "请帮我合成一个工作台",
            "杀死这只僵尸",
            "你是我的好朋友",
            "把木头放进箱子",
            "打开背包",
            "现在需要多少石头",
        };
        for (String s : same) {
            assertEquals(s, c.correct(s), "不该改动：" + s);
        }
    }

    @Test
    void blankAndAsciiUntouched() {
        L0Corrector c = builtinCorrector();
        assertEquals("", c.correct(""));
        assertEquals("hello yumoai", c.correct("hello yumoai"));
    }

    @Test
    void explicitRuleIsForcedEvenIfNotFuzzy(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("rules.txt"), "下届之星=>下界之星\n", StandardCharsets.UTF_8);
        VoiceLexicon lex = VoiceLexicon.load(dir);
        L0Corrector c = new L0Corrector(PinyinTable.loadDefault(), lex);
        assertEquals("下界之星", c.correct("下届之星"));
    }

    @Test
    void diskExtraFileAppendsToBuiltin(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("extra.txt"), "# 玩家自定义\n超级电脑\n下届=>下界\n", StandardCharsets.UTF_8);
        VoiceLexicon lex = VoiceLexicon.load(dir);
        assertTrue(lex.words().contains("石头"), "内置 minecraft 词还在");
        assertTrue(lex.words().contains("幽梦"), "内置 yumoai 词还在");
        assertTrue(lex.words().contains("超级电脑"), "追加的词生效");
        assertTrue(lex.rules().contains(new VoiceLexicon.Rule("下届", "下界")), "规则生效");
        L0Corrector c = new L0Corrector(PinyinTable.loadDefault(), lex);
        assertEquals("下界之星", c.correct("下届之星"));
    }

    @Test
    void diskSameNameOverridesBuiltinOnly(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("minecraft.txt"), "# 只留这一个词\n测试方块\n", StandardCharsets.UTF_8);
        VoiceLexicon lex = VoiceLexicon.load(dir);
        assertTrue(lex.words().contains("测试方块"));
        assertFalse(lex.words().contains("石头"), "同名内置文件被整份覆盖");
        assertTrue(lex.words().contains("幽梦"), "另一个内置文件不受影响");
    }

    @Test
    void emptyOverrideClearsThatBuiltinFile(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("minecraft.txt"), "", StandardCharsets.UTF_8);
        VoiceLexicon lex = VoiceLexicon.load(dir);
        assertFalse(lex.words().contains("石头"));
        assertTrue(lex.words().contains("幽梦"));
    }

    @Test
    void missingDiskDirFallsBackToBuiltin(@TempDir Path dir) throws Exception {
        VoiceLexicon lex = VoiceLexicon.load(dir.resolve("not-there"));
        assertTrue(lex.words().contains("石头"));
        assertTrue(lex.words().contains("幽梦"));
    }

    @Test
    void ensureDefaultFilesCopiesOnceAndKeepsPlayerEdits(@TempDir Path dir) throws Exception {
        Path lexDir = dir.resolve("voice-lexicon");
        int written = VoiceLexicon.ensureDefaultFiles(lexDir);
        assertEquals(2, written);
        assertTrue(Files.isRegularFile(lexDir.resolve("minecraft.txt")));
        assertTrue(Files.isRegularFile(lexDir.resolve("yumoai.txt")));
        Files.writeString(lexDir.resolve("yumoai.txt"), "# 玩家改过\n", StandardCharsets.UTF_8);
        assertEquals(0, VoiceLexicon.ensureDefaultFiles(lexDir));
        assertEquals("# 玩家改过\n", Files.readString(lexDir.resolve("yumoai.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void injectableBuiltinChecksOverrideAndAppendOrder(@TempDir Path dir) throws Exception {
        Function<String, InputStream> fakeBuiltin = name -> {
            if (name.equals("minecraft.txt")) {
                return new ByteArrayInputStream("内置甲\n".getBytes(StandardCharsets.UTF_8));
            }
            if (name.equals("yumoai.txt")) {
                return new ByteArrayInputStream("本模组词\n内置乙=>改乙\n".getBytes(StandardCharsets.UTF_8));
            }
            return null;
        };
        Files.writeString(dir.resolve("minecraft.txt"), "覆盖甲\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("b_extra.txt"), "追加乙\n", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("a_extra.txt"), "追加甲\n", StandardCharsets.UTF_8);
        VoiceLexicon lex = VoiceLexicon.load(dir, fakeBuiltin);
        List<String> w = lex.words();
        assertTrue(w.containsAll(List.of("覆盖甲", "本模组词", "追加甲", "追加乙")));
        assertFalse(w.contains("内置甲"), "同名文件覆盖内置");
        assertTrue(lex.rules().contains(new VoiceLexicon.Rule("内置乙", "改乙")));
        int firstA = w.indexOf("追加甲");
        int firstB = w.indexOf("追加乙");
        assertTrue(firstA < firstB, "额外文件按文件名排序");
    }
}
