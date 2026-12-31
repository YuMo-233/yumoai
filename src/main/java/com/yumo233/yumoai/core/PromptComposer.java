package com.yumo233.yumoai.core;

import java.util.List;

import com.anthropic.models.messages.MessageParam;
import com.yumo233.yumoai.ChatTurn;

/** 把历史/照片/额外系统提示装配成 system prompt。 */
final class PromptComposer {

    private PromptComposer() {
    }

    /** 系统提示 = 基础提示（+ 世界状态等）+ 本次请求的附加段落。 */
    static String systemPrompt(UserTurn turn) {
        String base = YumoAiSession.resolveSystemPrompt(turn.chatTurn(), turn.imagePaths().size());
        return composeSystemPrompt(base, turn.extraSystem());
    }

    /**
     * 拼系统提示：基础提示在前，附加段落空就原样返回基础提示。
     *
     * <p>包可见，方便单测钉死「附加段落只进请求体」。</p>
     */
    static String composeSystemPrompt(String base, String extra) {
        if (extra == null || extra.isBlank()) {
            return base;
        }
        return base + "\n\n" + extra;
    }

    /** 包可见：给单测按这一轮算出实际要发的系统提示（含上下文来源）。 */
    static String systemPromptOf(UserTurn turn) {
        return systemPrompt(turn);
    }

    /**
     * 改计划时的附加系统段落：计划原文 + 一通要求。
     *
     * <p>单独拎出来是为了能单测「计划原文只在这里、不在消息里」这条。</p>
     */
    static String revisionExtra(String planJson) {
        String plan = planJson == null || planJson.isBlank()
                ? "（没有带计划原文，按玩家的要求重新出一份）"
                : planJson;
        return "## 正在改的计划（不是新对话，是改这一份）\n" + plan
                + "\n\n玩家对这份计划的修改要求写在用户消息里。"
                + "请按玩家的要求改。如果游戏要求先准备动作，请为新计划重新准备动作，"
                + "等动作工具返回成功后再用 submit_plan 提交**完整的新计划**。"
                + "只有建议的计划可以直接提交。"
                + "计划里要写："
                + "summary 一句话说清干什么，steps 全部重写（别只说改了哪步），"
                + "照旧用玩家能看懂的人话，不要出现任何工具名、参数名、字段名。";
    }

    /**
     * 一轮要发给引擎的东西：历史里写什么、系统提示词按哪一轮算、是不是带图的 user 消息、
     * 以及只在本次请求里追加到系统提示后面的额外段落（例如玩家要改的那份计划原文）。
     *
     * <p>{@code extraSystem} 只进请求体，不进历史、不进聊天区 —— 注入的计划原文
     * 玩家不该在消息里看到（他看的是卡片和详情面板）。</p>
     *
     * <p>包可见，方便单测直接驱动 {@link ConversationRunner#attempt}（main 侧把这条 record 从
     * private 提了上来）。</p>
     *
     * @param historyText 落进历史 / 聊天栏的文字
     * @param chatTurn    这一轮的类型（普通对话 / 拍照轮）和玩家说的话，上下文来源按它计算
     * @param photoMessage 带图的 user 消息；{@code null} = 纯文字
     * @param extraSystem 只进请求体的系统提示附加段
     * @param imagePaths  截图落盘的相对路径，按发送顺序排列
     * @param requiresVision 换节点时也必须确认视觉能力
     */
    record UserTurn(String historyText, ChatTurn chatTurn, MessageParam photoMessage, String extraSystem,
                    List<String> imagePaths, boolean requiresVision) {
        UserTurn(String historyText, ChatTurn chatTurn, MessageParam photoMessage, String extraSystem,
                 String imagePath) {
            this(historyText, chatTurn, photoMessage, extraSystem, YumoAiHistory.pathsOf(imagePath), false);
        }

        String imagePath() {
            return imagePaths.isEmpty() ? null : imagePaths.getFirst();
        }
    }
}
