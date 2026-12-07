package com.yumo233.yumoai.plan;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 计划文字清洗：把模型偶尔写进计划的工具名、参数字段名剃掉，只留人话。
 *
 * <p>模型有时候会照抄工具定义，写出「使用 send_mail 工具给 #2 号国发送 kind 为 declare_war 的信件」
 * 这种玩家看不懂的句子。计划卡与详情面板只给玩家看，所以展示前先过一遍这里：
 * 去掉 {@code snake_case} 标识符、常见字段名、以及「用 X 工具」「kind 为 Y 的」这类句式，
 * 剩下的中文照旧保留。清洗不改计划本身的意思，只删内部名字。</p>
 *
 * <p>纯静态工具类，不碰任何游戏对象，单测直接调。</p>
 */
public final class PlanText {

    /** 太常见的字段 / 参数名：单独出现时直接去掉（大小写不敏感）。 */
    private static final Set<String> FIELD_WORDS = Set.of(
            "kind", "type", "action", "tool", "tools", "param", "params", "input", "inputs",
            "arg", "args", "json", "payload", "field", "fields", "id", "ids", "name", "names",
            "summary", "steps", "step", "title", "detail", "risk", "value", "values", "target"
    );

    /** 「用 X 工具」「调用 X」这类句式。 */
    private static final Pattern CALL_PHRASE = Pattern.compile(
            "(使用|用|调用|通过|借助|经由)\\s*[A-Za-z_][A-Za-z0-9_.]*\\s*(这个|那个)?\\s*(工具|函数|接口)?\\s*",
            Pattern.CASE_INSENSITIVE);

    /** 「kind 为 X 的」「type：Y」这类字段赋值片段。 */
    private static final Pattern FIELD_ASSIGN = Pattern.compile(
            "\\b[A-Za-z_][A-Za-z0-9_]*\\s*(为|是|等于|=|：|:)\\s*[A-Za-z_][A-Za-z0-9_.]*\\s*的?",
            Pattern.CASE_INSENSITIVE);

    /** 带下划线的标识符：send_mail / declare_war / set_city_policy / order_army。 */
    private static final Pattern SNAKE_TOKEN = Pattern.compile(
            "[A-Za-z][A-Za-z0-9]*(?:_[A-Za-z0-9]+)+");

    /** 剩下的裸英文词（处理 FIELD_WORDS 里的）。 */
    private static final Pattern WORD = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    private static final Pattern SPACES = Pattern.compile("[ \\t\\u00a0]+");
    private static final Pattern REPEAT_PUNCT = Pattern.compile("([，,、；;])(\\s*[，,、；;])+");
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("[（(]\\s*[）)]");

    /** 空花括号 / 空方括号也是模型交出来的空壳，一样删掉。 */
    private static final Pattern EMPTY_STRUCTURE = Pattern.compile("\\{\\s*}|\\[\\s*]");
    private static final Pattern LEADING_JUNK = Pattern.compile("^[\\s，,、；;。:：]+");
    private static final Pattern TRAILING_JUNK = Pattern.compile("[\\s，,、；;]+$");

    private PlanText() {
    }

    /**
     * 清洗一段计划文字。
     *
     * @param raw 模型原文，可为 null
     * @return 只含人话的文本；原文全是内部名字时返回空串
     */
    public static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String text = SPACES.matcher(raw.replace('\n', ' ').replace('\r', ' ')).replaceAll(" ").trim();
        if (text.isEmpty()) {
            return "";
        }
        text = text.replace("`", "");
        text = CALL_PHRASE.matcher(text).replaceAll(" ");
        text = FIELD_ASSIGN.matcher(text).replaceAll(" ");
        text = SNAKE_TOKEN.matcher(text).replaceAll(" ");
        text = dropFieldWords(text);
        text = EMPTY_BRACKETS.matcher(text).replaceAll("");
        text = EMPTY_STRUCTURE.matcher(text).replaceAll("");
        text = REPEAT_PUNCT.matcher(text).replaceAll("$1");
        text = SPACES.matcher(text).replaceAll(" ");
        text = LEADING_JUNK.matcher(text).replaceAll("");
        text = TRAILING_JUNK.matcher(text).replaceAll("");
        return text.trim();
    }

    /** 把 FIELD_WORDS 里的裸英文词删掉（其余英文原样保留，免得误伤专有名词）。 */
    private static String dropFieldWords(String text) {
        var matcher = WORD.matcher(text);
        StringBuilder sb = new StringBuilder(text.length());
        while (matcher.find()) {
            String word = matcher.group();
            if (FIELD_WORDS.contains(word.toLowerCase(java.util.Locale.ROOT))) {
                matcher.appendReplacement(sb, " ");
            } else {
                matcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(word));
            }
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}
