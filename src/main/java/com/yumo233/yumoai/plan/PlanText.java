package com.yumo233.yumoai.plan;

import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 计划文字清洗：把模型偶尔写进计划的工具名、字段名、参数名和 JSON 残片剃掉，只留人话。
 *
 * <p>1.1.3 只认工具名（{@code send_mail} 这种）和固定字段词；worldbox 联调发现正文里还会漏
 * {@code toPolityId=2}、{@code {" ":" "," ":2}} 这类参数级垃圾。1.1.4 起按下面顺序处理：</p>
 * <ol>
 *   <li>「使用 X 工具」句式、反引号包起来的内部名字；</li>
 *   <li>JSON 花括号 / 方括号；</li>
 *   <li>带引号的键值对（{@code "key":"value"}、{@code 'key':2}）；</li>
 *   <li>裸的 {@code key=value} / {@code key: value}；</li>
 *   <li>「kind 为 X 的」句式、snake_case、camelCase、固定字段词；</li>
 *   <li>空白与标点收尾。</li>
 * </ol>
 *
 * <p>键名一律当内部名字删；值里带中文的（{@code cityName=赤岩城}）把值留下 —— 那是给人看的内容。
 * 纯人话（中文、数字、城名、国名、「派 1 号军队去打 2 号城」）原样保留，不因为像参数就砍。</p>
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

    /** 「用 X 工具」「调用 X」这类句式；名字允许被反引号包着。 */
    private static final Pattern CALL_PHRASE = Pattern.compile(
            "(使用|用|调用|通过|借助|经由)\\s*(?:工具|函数|接口|命令)?\\s*`?[A-Za-z_][A-Za-z0-9_.=]*`?"
                    + "\\s*(?:这个|那个)?\\s*(?:工具|函数|接口)?\\s*",
            Pattern.CASE_INSENSITIVE);

    /** 反引号包起来的一段：内部名字整段删，人话只脱引号留内容。 */
    private static final Pattern BACKTICK_SPAN = Pattern.compile("`([^`]*)`");

    /** 反引号里只由 ASCII 标识符 / 参数语法组成、且至少有一个字母 —— 当内部名字处理。 */
    private static final Pattern INTERNAL_SPAN = Pattern.compile(
            "[A-Za-z0-9_.:=\\s-]*[A-Za-z_][A-Za-z0-9_.:=\\s-]*");

    /** 反引号里的名字被删掉后剩下的「使用 工具」空壳。 */
    private static final Pattern ORPHAN_CALL = Pattern.compile(
            "(?:使用|用|调用|通过|借助|经由)\\s+(?:这个|那个)?\\s*(?:工具|函数|接口|命令)\\s*");

    /** 带引号的键值对：JSON 残片的主形态，键只认 ASCII（中文引号内容是人话，不能吃）。 */
    private static final Pattern QUOTED_KV = Pattern.compile(
            "([\"'])([A-Za-z0-9_ .-]*)\\1\\s*[:：=]\\s*(\"[^\"]*\"|'[^']*'|[^\\s,，。；;、(){}\\[\\]\"']*)");

    /** 键是 ASCII、值是中文：键删掉，值是人话，留下。 */
    private static final Pattern CJK_VALUE_KV = Pattern.compile(
            "\\b[A-Za-z_][A-Za-z0-9_.]*\\s*[：:=]\\s*([\\u4e00-\\u9fff][^\\s，。；;、()（）]*)");

    /** 裸的 key=value / key: value / key：value。 */
    private static final Pattern BARE_KV = Pattern.compile(
            "\\b[A-Za-z_][A-Za-z0-9_.]*\\s*[：:=]\\s*(\"[^\"]*\"|'[^']*'|[A-Za-z0-9_.-]+)");

    /** 「kind 为 X 的」「type：Y」这类字段赋值片段。 */
    private static final Pattern FIELD_ASSIGN = Pattern.compile(
            "\\b[A-Za-z_][A-Za-z0-9_]*\\s*(为|是|等于|=|：|:)\\s*[A-Za-z_][A-Za-z0-9_.]*\\s*的?",
            Pattern.CASE_INSENSITIVE);

    /** 带下划线的标识符：send_mail / declare_war / set_city_policy / order_army。 */
    private static final Pattern SNAKE_TOKEN = Pattern.compile(
            "[A-Za-z][A-Za-z0-9]*(?:_[A-Za-z0-9]+)+");

    /** camelCase 标识符：toPolityId / cityId / submitPlan。全大写的专有名词不碰。 */
    private static final Pattern CAMEL_TOKEN = Pattern.compile(
            "\\b[a-z][a-z0-9]*(?:[A-Z][a-z0-9]*)+\\b");

    /** 剩下的裸英文词（处理 FIELD_WORDS 里的）。 */
    private static final Pattern WORD = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");

    /** JSON 结构符号，无论是整段还是残片都不该出现在计划里。 */
    private static final Pattern JSON_BRACES = Pattern.compile("[{}\\[\\]]");
    private static final Pattern DOUBLE_QUOTE = Pattern.compile("\"");

    private static final Pattern SPACES = Pattern.compile("[ \\t\\u00a0]+");
    private static final Pattern PUNCT_RUN = Pattern.compile(
            "([，,、；;。！!？?])(?:\\s*[，,、；;。！!？?])+");
    private static final Pattern SPACED_PUNCT = Pattern.compile("\\s+([，,、；;：:])\\s+");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile("\\s+([，,、；;。！!？?：:])");
    private static final Pattern SPACE_AFTER_PUNCT = Pattern.compile(
            "([，,、；;。！!？?：:])\\s+(?=[\\u4e00-\\u9fff])");
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("[（(]\\s*[）)]");

    /** 空花括号 / 空方括号也是模型交出来的空壳，一样删掉。 */
    private static final Pattern EMPTY_STRUCTURE = Pattern.compile("\\{\\s*}|\\[\\s*]");
    private static final Pattern LEADING_JUNK = Pattern.compile("^[\\s，,、；;。:：]+");
    private static final Pattern TRAILING_JUNK = Pattern.compile("[\\s，,、；;：:]+$");
    private static final Pattern HAS_CHINESE = Pattern.compile("[\\u4e00-\\u9fff]");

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
        text = CALL_PHRASE.matcher(text).replaceAll(" ");
        text = stripBackticks(text);
        text = ORPHAN_CALL.matcher(text).replaceAll(" ");
        text = JSON_BRACES.matcher(text).replaceAll(" ");
        text = stripQuotedKv(text);
        text = stripCjkValueKv(text);
        text = stripBareKv(text);
        text = FIELD_ASSIGN.matcher(text).replaceAll(" ");
        text = SNAKE_TOKEN.matcher(text).replaceAll(" ");
        text = CAMEL_TOKEN.matcher(text).replaceAll(" ");
        text = dropFieldWords(text);
        text = DOUBLE_QUOTE.matcher(text).replaceAll(" ");
        // 兜底：走到这里还有等号，说明是没被上面规则认出来的参数残片，也不给玩家看。
        text = text.replace('=', ' ');
        text = EMPTY_BRACKETS.matcher(text).replaceAll("");
        text = EMPTY_STRUCTURE.matcher(text).replaceAll("");
        text = PUNCT_RUN.matcher(text).replaceAll("$1");
        text = SPACED_PUNCT.matcher(text).replaceAll(" ");
        text = SPACE_BEFORE_PUNCT.matcher(text).replaceAll("$1");
        text = SPACE_AFTER_PUNCT.matcher(text).replaceAll("$1");
        text = SPACES.matcher(text).replaceAll(" ");
        text = LEADING_JUNK.matcher(text).replaceAll("");
        text = TRAILING_JUNK.matcher(text).replaceAll("");
        return text.trim();
    }

    /** 反引号包起来的一段：内部名字整段删，人话脱引号留内容。 */
    private static String stripBackticks(String text) {
        return replaceMatches(BACKTICK_SPAN, text, m -> {
            String content = m.group(1).trim();
            return INTERNAL_SPAN.matcher(content).matches() ? " " : content;
        }).replace("`", " ");
    }

    /** 带引号的键值对：值带中文就留值，纯 ASCII / 数字当内部数据整段删。 */
    private static String stripQuotedKv(String text) {
        return replaceMatches(QUOTED_KV, text, m -> {
            String value = unwrap(m.group(3));
            return HAS_CHINESE.matcher(value).find() ? " " + value + " " : " ";
        });
    }

    /** 键是内部名、值是中文：留值不留键（「cityName=赤岩城」→「赤岩城」）。 */
    private static String stripCjkValueKv(String text) {
        return replaceMatches(CJK_VALUE_KV, text, m -> " " + m.group(1) + " ");
    }

    /** 裸的 key=value / key: value：值带中文就留值，其余整段删。 */
    private static String stripBareKv(String text) {
        return replaceMatches(BARE_KV, text, m -> {
            String value = unwrap(m.group(1));
            return HAS_CHINESE.matcher(value).find() ? " " + value + " " : " ";
        });
    }

    /** 去掉引号（带引号的值已经处理完，剩下的引号都是残片）。 */
    private static String unwrap(String value) {
        if (value != null && value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1).trim();
            }
        }
        return value == null ? "" : value.trim();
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
                matcher.appendReplacement(sb, Matcher.quoteReplacement(word));
            }
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /** 逐段替换，保留未匹配的原文；替换串里带 $ / \ 也不会被当成组引用。 */
    private static String replaceMatches(Pattern pattern, String text, Function<Matcher, String> replacer) {
        Matcher m = pattern.matcher(text);
        StringBuilder sb = new StringBuilder(text.length());
        int last = 0;
        while (m.find()) {
            sb.append(text, last, m.start());
            sb.append(replacer.apply(m));
            last = m.end();
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }
}
