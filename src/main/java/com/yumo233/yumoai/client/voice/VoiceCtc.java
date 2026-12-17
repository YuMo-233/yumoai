package com.yumo233.yumoai.client.voice;

import java.util.ArrayList;
import java.util.List;

/** CTC 贪心解码与 tokens.txt 解析（纯 Java，方便单测）。 */
public final class VoiceCtc {

    private VoiceCtc() {
    }

    /** 解析 tokens.txt：每行「符号 id」（也兼容「id 符号」），返回按 id 索引的数组。 */
    public static String[] parseTokens(List<String> lines) {
        List<int[]> ids = new ArrayList<>();
        List<String> syms = new ArrayList<>();
        int maxId = -1;
        for (String raw : lines) {
            if (raw == null) {
                continue;
            }
            String line = raw;
            if (line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int id = -1;
            String symbol = null;
            int lastSp = line.lastIndexOf(' ');
            if (lastSp > 0) {
                String tail = line.substring(lastSp + 1).trim();
                String head = line.substring(0, lastSp).trim();
                int v = parseIntOrMinus(tail);
                if (v >= 0) {
                    id = v;
                    symbol = head;
                } else {
                    int sp = line.indexOf(' ');
                    String first = line.substring(0, sp).trim();
                    v = parseIntOrMinus(first);
                    if (v >= 0) {
                        id = v;
                        symbol = line.substring(sp + 1).trim();
                    }
                }
            } else {
                int v = parseIntOrMinus(line);
                if (v >= 0) {
                    id = v;
                    symbol = "";
                }
            }
            if (id < 0 || symbol == null) {
                continue;
            }
            ids.add(new int[]{id});
            syms.add(symbol);
            if (id > maxId) {
                maxId = id;
            }
        }
        String[] table = new String[maxId + 1];
        for (int i = 0; i < ids.size(); i++) {
            table[ids.get(i)[0]] = syms.get(i);
        }
        return table;
    }

    private static int parseIntOrMinus(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * CTC 贪心解码：每帧取 argmax，合并连续重复，跳过 blank，再去掉控制标签。
     *
     * @param logits  扁平 logits，[frames * vocab]
     * @param frames  帧数
     * @param vocab   词表大小
     * @param blankId blank 的 id
     * @param tokens  按 id 索引的词表
     */
    public static String decode(float[] logits, int frames, int vocab, int blankId, String[] tokens) {
        if (logits == null || frames <= 0 || vocab <= 0 || tokens == null) {
            return "";
        }
        StringBuilder raw = new StringBuilder();
        int prev = -1;
        for (int f = 0; f < frames; f++) {
            int base = f * vocab;
            if (base + vocab > logits.length) {
                break;
            }
            int best = 0;
            float bestVal = logits[base];
            for (int v = 1; v < vocab; v++) {
                float val = logits[base + v];
                if (val > bestVal) {
                    bestVal = val;
                    best = v;
                }
            }
            if (best == prev) {
                continue;
            }
            prev = best;
            if (best == blankId) {
                continue;
            }
            if (best < tokens.length) {
                String tok = tokens[best];
                if (tok != null) {
                    raw.append(tok);
                }
            }
        }
        return clean(raw.toString());
    }

    /** 去掉 {@code <|...|>} 控制标签，SentencePiece 的 ▁ 还原成空格，收尾压空白。 */
    public static String clean(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        int i = 0;
        int n = raw.length();
        while (i < n) {
            if (i + 1 < n && raw.charAt(i) == '<' && raw.charAt(i + 1) == '|') {
                int end = raw.indexOf("|>", i + 2);
                if (end >= 0) {
                    i = end + 2;
                    continue;
                }
            }
            char c = raw.charAt(i);
            sb.append(c == '\u2581' ? ' ' : c);
            i++;
        }
        String out = sb.toString();
        out = out.replaceAll(" +", " ");
        return out.trim();
    }
}
