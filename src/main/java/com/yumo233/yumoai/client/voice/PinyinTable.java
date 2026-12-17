package com.yumo233.yumoai.client.voice;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** 汉字→拼音（不带声调）表，数据来自 resources 下的生成文件，不引第三方拼音库。 */
public final class PinyinTable {

    public static final String RESOURCE = "/assets/yumoai/voice/pinyin.txt";

    private final Map<Character, String[]> readings;

    private PinyinTable(Map<Character, String[]> readings) {
        this.readings = readings;
    }

    public static PinyinTable loadDefault() {
        try (InputStream in = PinyinTable.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("缺少拼音表资源：" + RESOURCE);
            }
            return load(in);
        } catch (IOException e) {
            throw new IllegalStateException("读取拼音表失败：" + e.getMessage(), e);
        }
    }

    public static PinyinTable load(InputStream in) throws IOException {
        Map<Character, String[]> map = new HashMap<>(8192);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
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
                int sp = line.indexOf(' ');
                if (sp <= 0 || sp == line.length() - 1) {
                    continue;
                }
                String chPart = line.substring(0, sp).trim();
                if (chPart.codePointCount(0, chPart.length()) != 1) {
                    continue;
                }
                char ch = chPart.charAt(0);
                String[] parts = line.substring(sp + 1).trim().split(",");
                String[] cleaned = new String[parts.length];
                int n = 0;
                for (String part : parts) {
                    String syl = part.trim().toLowerCase();
                    if (!syl.isEmpty()) {
                        cleaned[n++] = syl;
                    }
                }
                if (n == 0) {
                    continue;
                }
                String[] value = new String[n];
                System.arraycopy(cleaned, 0, value, 0, n);
                map.put(ch, value);
            }
        }
        return new PinyinTable(map);
    }

    /** 某个字的全部读音（第一个为常用读音）；表里没有返回 null。 */
    public String[] readings(char c) {
        return readings.get(c);
    }

    /** 常用读音；表里没有返回 null。 */
    public String primary(char c) {
        String[] r = readings.get(c);
        return r == null || r.length == 0 ? null : r[0];
    }

    public int size() {
        return readings.size();
    }
}
