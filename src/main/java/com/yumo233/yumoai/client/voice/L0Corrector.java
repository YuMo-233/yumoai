package com.yumo233.yumoai.client.voice;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * L0 本地纠错：只靠内置词表和拼音，把同音/近音错字改成正确的 MC 名词。
 *
 * <p>纯本地、离线、不调模型；音频和文本都不出本机。规则顺序：
 * 玩家定向规则 → 整词同音 → 近音（长度 ≥ 3）→ 融合同音（如 恋人→烈焰人）；
 * 常见口语停用词原样保留，避免把正常句子改坏。</p>
 */
public final class L0Corrector {

    private static final int MIN_WORD_LEN = 2;
    private static final int MAX_WORD_LEN = 6;
    private static final double NEAR_COST = 0.5;
    private static final double NO_MATCH = 9.0;

    private static final String[] STOPWORDS_RAW = {
            "什么", "怎么", "为什么", "可以", "我们", "你们", "他们", "一下", "一个", "现在",
            "需要", "帮我", "请问", "哪里", "这个", "那个", "就是", "不是", "有没有", "能不能",
            "告诉我", "我的", "你的", "一些", "然后", "如果", "但是", "因为", "所以", "还是",
            "知道", "应该", "开始", "停止", "打开", "关闭", "看看", "一次", "一点", "这里",
            "那里", "东西", "时候", "已经", "没有", "你好", "好玩", "真好玩", "正在", "攻击",
            "放进", "放到", "做个", "合成", "方块", "世界", "比较", "出来", "去挖", "给我",
            "还有", "一根", "几颗"
    };

    private static final class Entry {
        final String word;
        final String[] syl;
        final String[] can;

        Entry(String word, String[] syl, String[] can) {
            this.word = word;
            this.syl = syl;
            this.can = can;
        }
    }

    private final PinyinTable pinyin;
    private final VoiceLexicon lexicon;
    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, List<Entry>> byKey = new HashMap<>();
    private final List<String> stopwords;
    private final List<VoiceLexicon.Rule> rules;

    public L0Corrector(PinyinTable pinyin, VoiceLexicon lexicon) {
        this.pinyin = pinyin;
        this.lexicon = lexicon;
        Set<String> stop = new LinkedHashSet<>();
        for (String s : STOPWORDS_RAW) {
            stop.add(s);
        }
        List<String> sortedStop = new ArrayList<>(stop);
        sortedStop.sort(Comparator.comparingInt(String::length).reversed());
        this.stopwords = List.copyOf(sortedStop);

        List<VoiceLexicon.Rule> sortedRules = new ArrayList<>(lexicon.rules());
        sortedRules.sort(Comparator.comparingInt((VoiceLexicon.Rule r) -> r.wrong().length()).reversed());
        this.rules = List.copyOf(sortedRules);

        for (String raw : lexicon.words()) {
            String word = raw == null ? "" : raw.trim();
            if (word.length() < MIN_WORD_LEN || word.length() > MAX_WORD_LEN || !allCjk(word)) {
                continue;
            }
            String[] syl = syllables(word);
            if (syl == null) {
                continue;
            }
            String[] can = new String[syl.length];
            StringBuilder key = new StringBuilder();
            for (int i = 0; i < syl.length; i++) {
                can[i] = canon(syl[i]);
                if (i > 0) {
                    key.append(' ');
                }
                key.append(can[i]);
            }
            Entry entry = new Entry(word, syl, can);
            entries.add(entry);
            byKey.computeIfAbsent(key.toString(), k -> new ArrayList<>()).add(entry);
        }
    }

    public PinyinTable pinyin() {
        return pinyin;
    }

    public VoiceLexicon lexicon() {
        return lexicon;
    }

    /** 纠正一句识别文本；没有把握的地方原样保留。 */
    public String correct(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String t = text;
        for (VoiceLexicon.Rule r : rules) {
            if (t.contains(r.wrong())) {
                t = t.replace(r.wrong(), r.right());
            }
        }
        StringBuilder out = new StringBuilder(t.length() + 8);
        int n = t.length();
        int i = 0;
        while (i < n) {
            char ch = t.charAt(i);
            if (!isCjk(ch)) {
                out.append(ch);
                i++;
                continue;
            }
            int j = i;
            while (j < n && isCjk(t.charAt(j))) {
                j++;
            }
            String stop = matchStopword(t, i);
            if (stop != null) {
                out.append(stop);
                i += stop.length();
                continue;
            }
            int maxL = Math.min(MAX_WORD_LEN, j - i);
            String bestWord = null;
            int bestSpan = 0;

            // 1) 整词同音（忽略声调，允许 zh/z 这类等价）
            for (int L = maxL; L >= MIN_WORD_LEN && bestWord == null; L--) {
                String seg = t.substring(i, i + L);
                String[] s = syllables(seg);
                if (s == null) {
                    continue;
                }
                List<Entry> hit = byKey.get(keyOf(s));
                if (hit == null) {
                    continue;
                }
                Entry pick = null;
                int bestDiff = Integer.MAX_VALUE;
                for (Entry h : hit) {
                    int same = 0;
                    int diff = 0;
                    for (int k = 0; k < L; k++) {
                        if (h.word.charAt(k) == seg.charAt(k)) {
                            same++;
                        } else {
                            diff++;
                        }
                    }
                    if (same == 0) {
                        continue;
                    }
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        pick = h;
                    }
                }
                if (pick != null) {
                    bestWord = pick.word;
                    bestSpan = L;
                }
            }

            // 2) 近音同长度：只对 3 个字及以上启用，且至少有一个字一致
            if (bestWord == null) {
                outerNear:
                for (int L = maxL; L >= MIN_WORD_LEN; L--) {
                    String seg = t.substring(i, i + L);
                    String[] s = syllables(seg);
                    if (s == null) {
                        continue;
                    }
                    for (Entry x : entries) {
                        if (x.syl.length != L) {
                            continue;
                        }
                        int same = 0;
                        int diff = 0;
                        boolean ok = true;
                        for (int k = 0; k < L; k++) {
                            if (seg.charAt(k) == x.word.charAt(k)) {
                                same++;
                                continue;
                            }
                            diff++;
                            if (phen(s[k], x.syl[k]) > NEAR_COST) {
                                ok = false;
                                break;
                            }
                        }
                        if (L >= 3 && ok && diff > 0 && same > 0) {
                            bestWord = x.word;
                            bestSpan = L;
                            break outerNear;
                        }
                    }
                }
            }

            // 3) 融合同音：多吞/少吞一个音节（如 恋人 → 烈焰人）
            if (bestWord == null) {
                outerFusion:
                for (int L = maxL; L >= MIN_WORD_LEN; L--) {
                    String seg = t.substring(i, i + L);
                    String[] s = syllables(seg);
                    if (s == null) {
                        continue;
                    }
                    for (Entry x : entries) {
                        if (x.syl.length != L + 1) {
                            continue;
                        }
                        for (int p = 1; p <= L - 1; p++) {
                            if (p > 1 && !t.substring(i, i + p - 1).equals(x.word.substring(0, p - 1))) {
                                continue;
                            }
                            if (!fusionPair(s[p - 1], x.syl[p - 1], x.syl[p])) {
                                continue;
                            }
                            if (!t.substring(i + p, i + L).equals(x.word.substring(p + 1))) {
                                continue;
                            }
                            bestWord = x.word;
                            bestSpan = L;
                            break outerFusion;
                        }
                    }
                }
            }

            if (bestWord != null) {
                out.append(bestWord);
                i += bestSpan;
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    private String matchStopword(String text, int at) {
        for (String sw : stopwords) {
            if (text.startsWith(sw, at)) {
                return sw;
            }
        }
        return null;
    }

    private String[] syllables(String text) {
        String[] out = new String[text.length()];
        for (int i = 0; i < text.length(); i++) {
            String syl = pinyin.primary(text.charAt(i));
            if (syl == null) {
                return null;
            }
            out[i] = syl;
        }
        return out;
    }

    private static String keyOf(String[] syl) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < syl.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(canon(syl[i]));
        }
        return sb.toString();
    }

    private static boolean allCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!isCjk(s.charAt(i))) {
                return false;
            }
        }
        return !s.isEmpty();
    }

    static boolean isCjk(char c) {
        return c >= '\u4e00' && c <= '\u9fff';
    }

    /** 模糊等价：zh/z、ch/c、sh/s、r/l、f/h、后鼻音 ng/n。 */
    static String canon(String s) {
        String c = s;
        if (c.startsWith("zh")) {
            c = "z" + c.substring(2);
        } else if (c.startsWith("ch")) {
            c = "c" + c.substring(2);
        } else if (c.startsWith("sh")) {
            c = "s" + c.substring(2);
        }
        if (c.startsWith("r")) {
            c = "l" + c.substring(1);
        } else if (c.startsWith("f")) {
            c = "h" + c.substring(1);
        }
        if (c.endsWith("ng")) {
            c = c.substring(0, c.length() - 1);
        }
        return c;
    }

    private static String[] splitCanon(String syllable) {
        String c = canon(syllable);
        if (c.isEmpty()) {
            return new String[]{"", ""};
        }
        int initialLen = 1;
        if (c.length() >= 2) {
            char a = c.charAt(0);
            char b = c.charAt(1);
            if ((a == 'z' || a == 'c' || a == 's') && b == 'h') {
                initialLen = 2;
            }
        }
        return new String[]{c.substring(0, initialLen), c.substring(initialLen)};
    }

    private static double phen(String a, String b) {
        if (canon(a).equals(canon(b))) {
            return 0.0;
        }
        String[] x = splitCanon(a);
        String[] y = splitCanon(b);
        if (x[0].equals(y[0]) && levenshtein(x[1], y[1]) <= 1) {
            return NEAR_COST;
        }
        return NO_MATCH;
    }

    private static boolean fusionPair(String sSyl, String w1Syl, String w2Syl) {
        String[] a = splitCanon(sSyl);
        String[] b = splitCanon(w1Syl);
        String i1 = a[0];
        String f1 = a[1];
        String i2 = b[0];
        String f2 = b[1];
        if (!i1.equals(i2)) {
            return false;
        }
        if (f1.isEmpty() || f2.isEmpty()) {
            return false;
        }
        if (f1.charAt(0) != f2.charAt(0) || f1.length() <= f2.length() || levenshtein(f1, f2) > 2) {
            return false;
        }
        if (f1.length() < 2) {
            return false;
        }
        String raw2 = w2Syl.toLowerCase(Locale.ROOT);
        String suffix = f1.substring(f1.length() - 2);
        return raw2.endsWith(suffix);
    }

    private static int levenshtein(String a, String b) {
        int m = a.length();
        int n = b.length();
        int[] prev = new int[n + 1];
        int[] cur = new int[n + 1];
        for (int j = 0; j <= n; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= m; i++) {
            cur[0] = i;
            for (int j = 1; j <= n; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = cur;
            cur = tmp;
        }
        return prev[n];
    }
}
