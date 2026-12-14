package com.yumo233.yumoai;

import java.util.function.Consumer;
import java.util.function.Supplier;

import com.yumo233.yumoai.core.PhotoStore;
import com.yumo233.yumoai.core.YumoAiClient;
import com.yumo233.yumoai.core.YumoAiRuntime;
import com.yumo233.yumoai.core.YumoAiScreenshot;
import com.yumo233.yumoai.core.YumoAiSession;
import com.yumo233.yumoai.core.YumoAiTools;
import com.yumo233.yumoai.core.VisionCapability;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.plan.AiPlan;
import com.yumo233.yumoai.plan.PlanListener;
import com.yumo233.yumoai.tool.AiTool;
import com.yumo233.yumoai.tool.ToolObserver;
import com.yumo233.yumoai.ui.YumoAiUi;

import net.neoforged.fml.loading.FMLEnvironment;

/**
 * Yumo AI 对外唯一入口。
 *
 * <p>别的模组只要在 {@code build.gradle} 里加一行依赖，就能用这里的静态方法拿到
 * 「本地大模型对话」能力，不用管引擎进程、不用管协议、不用管界面：</p>
 *
 * <pre>{@code
 * implementation "com.yumo233:yumoai:1.0.0"
 * }</pre>
 *
 * <h2>三条纪律</h2>
 * <ul>
 *   <li>所有 public 方法都能<b>在客户端线程直接调</b>，内部自己切线程。</li>
 *   <li>回调一律回到客户端线程，可以直接改 UI。</li>
 *   <li>本类的签名里只有 {@code String} / 基本类型 / 自己的接口。
 *       界面库（ApricityUI）和协议库（anthropic-java）的类型一概不出现，
 *       以后换实现不用改别人的代码。</li>
 * </ul>
 *
 * <p>不装默认界面也能用：只用 {@link #chat} 的模组完全不必打开 HUD 或面板。</p>
 */
public final class YumoAi {

    private YumoAi() {
    }

    // ================================================================== 引擎

    /**
     * 引擎是否已就绪（进程活着 + {@code /health} 通过 + 协议自检通过）。
     *
     * <p>没就绪时照样可以调 {@link #chat}，它会自己先把引擎拉起来。</p>
     */
    public static boolean isReady() {
        return YumoAiRuntime.state() == YumoAiRuntime.State.READY;
    }

    /** 引擎是否正在启动（首次加载大模型可能要等一两分钟）。 */
    public static boolean isStarting() {
        return YumoAiRuntime.state() == YumoAiRuntime.State.STARTING;
    }

    /** 手拉起引擎；正常情况下不用调，第一次 {@link #chat} 或进游戏时会自动起。 */
    public static void startEngine() {
        YumoAiRuntime.ensureStarted(() -> { }, err -> YumoAiMod.LOGGER.warn("[yumoai-ai] 启动引擎失败：{}", err));
    }

    /** 关掉引擎（连同它拉起的子进程）。关了之后下次 {@link #chat} 会重新起。 */
    public static void stopEngine() {
        YumoAiClient.invalidateClient();
        YumoAiRuntime.shutdown();
    }

    /** 状态词：就绪 / 启动中 / 启动失败 / 未启动。适合直接显示给玩家。 */
    public static String engineStateText() {
        return YumoAiRuntime.stateText();
    }

    /** 上一次启动失败的原因（中文人话）；没失败过是空串。 */
    public static String engineError() {
        return YumoAiRuntime.lastError();
    }

    /** 引擎当前占用端口；没起来是 -1。 */
    public static int enginePort() {
        return YumoAiRuntime.port();
    }

    // ================================================================== 对话

    /**
     * 发一句话，流式收回复。
     *
     * <p>立刻返回，不等模型。引擎没起来会先自动拉起（可能等几十秒到两分钟），
     * 期间不会有任何回调，就绪后才开始出字。回调<b>全部在客户端线程</b>。</p>
     *
     * <p>成功的一轮（user + assistant）会写进全局共享历史，
     * 默认聊天面板看到的就是同一段历史；失败 / 取消的轮次不进历史。</p>
     *
     * <p>同时只跑一轮：新一轮会把旧的顶掉（旧的那轮不再回调），别并发发。
     * 消息是空的会立刻 {@link ChatCallbacks#onError(String)}，不会去碰引擎。</p>
     *
     * @param userMessage 玩家说的话，空白会被当成空消息直接回调 {@code onError}
     * @param callbacks   回调；传 {@code null} 也可以（那就只看默认面板里的显示）
     * @return 句柄，可以随时 {@link ChatHandle#cancel()} 掉
     */
    public static ChatHandle chat(String userMessage, ChatCallbacks callbacks) {
        ChatCallbacks cb = callbacks == null ? new ChatCallbacks() { } : callbacks;
        if (!isClient()) {
            cb.onError("AI 对话只能在客户端用，服务端没有界面也没有引擎。");
            return CancelledHandle.INSTANCE;
        }

        String text = userMessage == null ? "" : userMessage.trim();
        if (text.isEmpty()) {
            cb.onError("先说点什么吧。");
            return CancelledHandle.INSTANCE;
        }
        YumoAiUi.noteUserSent(text);

        return YumoAiClient.converse(text, wrapCallbacks(cb));
    }

    /**
     * 让 AI 在<b>现有计划</b>上改一版（详情面板的「继续规划」走这里）。
     *
     * <p>和 {@link #chat(String, ChatCallbacks)} 的唯一区别：把当前计划原文作为
     * 本次请求的附加系统段落带过去，并要求模型用 {@code submit_plan} 交回完整的新计划。
     * 计划原文只在请求体里，不进聊天记录，也不会出现在消息区。</p>
     *
     * @param instruction 玩家想怎么改（他在输入框里打的话）
     * @param planJson    当前计划原文（{@code AiPlan#toJson()}）
     * @return 句柄
     */
    public static ChatHandle revisePlan(String instruction, String planJson) {
        if (!isClient()) {
            return CancelledHandle.INSTANCE;
        }
        String text = instruction == null ? "" : instruction.trim();
        if (text.isEmpty()) {
            return CancelledHandle.INSTANCE;
        }
        YumoAiUi.noteUserSent(text);
        return YumoAiClient.revisePlan(text, planJson, wrapCallbacks(new ChatCallbacks() { }));
    }

    /**
     * 把内部「累计快照」监听器转成对外的 {@link ChatCallbacks}。
     *
     * <p>chat 和 sendPhoto 共用这一份，保证两条通道的回调语义完全一致。</p>
     */
    private static YumoAiClient.Listener wrapCallbacks(ChatCallbacks cb) {
        return new YumoAiClient.Listener() {
            /** 已经转发出去的累计长度，用来把「累计快照」切成「增量」。 */
            private String forwarded = "";

            @Override
            public void onDelta(String accumulated) {
                YumoAiUi.noteDelta(accumulated);

                // 内部给的是累计快照，对外的 ChatCallbacks#onDelta 约定是增量，这里切一刀。
                String snapshot = accumulated == null ? "" : accumulated;
                if (snapshot.startsWith(forwarded)) {
                    if (snapshot.length() > forwarded.length()) {
                        cb.onDelta(snapshot.substring(forwarded.length()));
                    }
                } else {
                    // 快照不连续（理论上不该发生）：整段再给一次，宁可重复也别丢字。
                    cb.onDelta(snapshot);
                }
                forwarded = snapshot;
            }

            @Override
            public void onDone(String full, boolean truncated) {
                YumoAiUi.noteFinished();
                if (truncated) {
                    cb.onTruncated(full);
                }
                cb.onDone(full);
            }

            @Override
            public void onError(String friendly) {
                YumoAiUi.noteFailed(friendly);
                cb.onError(friendly);
            }

            @Override
            public void onQueueHint(String friendly) {
                YumoAiUi.noteQueued(friendly);
            }

            @Override
            public void onToolCall(String name, String inputJson) {
                cb.onToolCall(name, inputJson);
            }

            @Override
            public void onToolDone(String name, boolean ok, String detail) {
                cb.onToolDone(name, ok, detail);
            }
        };
    }

    /** 有没有一轮对话正在进行。 */
    public static boolean isBusy() {
        return YumoAiUi.isBusy();
    }

    /**
     * 「AI 跑在：本机 / 玩家X / 手动节点」这一行文案；借不到算力时是「暂无可用算力」。
     *
     * <p>只在客户端有意义。这句是缓存值，不会做网络探测，随便在渲染里调。</p>
     */
    public static String currentNodeText() {
        return com.yumo233.yumoai.client.NodeSelector.get().current().hudText();
    }

    /** 清空这一局的对话历史（面板里也会跟着清干净）。 */
    public static void clearHistory() {
        YumoAiSession.clear();
        if (isClient()) {
            YumoAiUi.noteHistoryCleared();
        }
    }

    /** 当前历史里有几问几答（一问一答算一轮）。 */
    public static int historyTurns() {
        return YumoAiSession.history().turns();
    }

    /**
     * 设置本模组用的系统提示词（人设）。后设置的覆盖先设置的。
     *
     * <p>传 {@code null} 或空白就恢复默认：「你是游戏内的聊天助手，用简体中文简短回答」。</p>
     */
    public static void setSystemPrompt(String prompt) {
        YumoAiSession.setSystemPrompt(prompt);
    }

    /**
     * 设置上下文注入钩子：每轮请求前被调用一次，返回值拼到系统提示词末尾。
     *
     * <p>全局只有一个 {@code default} 来源，后设置的覆盖先设置的；传 {@code null} 取消。
     * 想多个模组各注入各的，用 {@link #registerContextSource(ContextSource)}。</p>
     */
    @Deprecated
    public static void setContextProvider(ContextProvider provider) {
        YumoAiSession.setContextProvider(provider);
    }

    /**
     * 注册一个上下文来源：每轮请求前在后台线程问一次，返回的文本按注册顺序拼在系统提示词末尾。
     *
     * <p>同一 id 再注册就是覆盖（位置不变）；某个来源抛异常只记一行日志，不影响其他来源和这轮请求。
     * 这是多来源注册，模组之间谁都不会盖掉谁，建议用这个而不是
     * {@link #setContextProvider(ContextProvider)}。</p>
     *
     * @throws IllegalArgumentException id 为空或空白
     */
    public static void registerContextSource(ContextSource source) {
        YumoAiSession.registerContextSource(source);
    }

    /** 注销一个上下文来源；没有这个 id 就什么都不做。 */
    public static void unregisterContextSource(String id) {
        YumoAiSession.unregisterContextSource(id);
    }

    /** 清掉所有上下文来源（含老接口注册的那个 default）。 */
    public static void clearContextSources() {
        YumoAiSession.clearContextSources();
    }

    // ================================================================== 工具调用

    /**
    /**
     * 注册一个工具（新写法：参数用 {@link com.yumo233.yumoai.api.ApiTool}）。
     *
     * <p>语义和下面的 {@link #registerTool(AiTool)} 一模一样，只是类型换成了对外那套。
     * 旧重载原样保留，老 addon 不用改。</p>
     */
    public static void registerTool(com.yumo233.yumoai.api.ApiTool tool) {
        // 旧重载在下面，别删
        registerTool(new AiTool() {
            @Override
            public String name() {
                return tool.name();
            }

            @Override
            public String description() {
                return tool.description();
            }

            @Override
            public String inputSchemaJson() {
                return tool.inputSchemaJson();
            }

            @Override
            public String humanLabel() {
                return tool.humanLabel();
            }

            @Override
            public void execute(String inputJson, com.yumo233.yumoai.tool.ToolReply reply) {
                tool.execute(inputJson, new com.yumo233.yumoai.api.ApiToolReply() {
                    @Override
                    public void ok(String resultJson) {
                        reply.ok(resultJson);
                    }

                    @Override
                    public void fail(String humanMessage) {
                        reply.fail(humanMessage);
                    }
                });
            }
        });
    }

    /**
     * 注册一个工具，模型在对话里就能调用它。
     *
     * <p>名字全局唯一（snake_case）；重复注册会抛 {@link IllegalArgumentException}。
     * 注册后所有 {@link #chat} / {@link #sendPhoto} 都会把工具表带给模型。</p>
     */
    public static void registerTool(AiTool tool) {
        YumoAiTools.register(tool);
    }

    /** 注销一个工具；名字不存在就静默忽略。 */
    public static void unregisterTool(String name) {
        YumoAiTools.unregister(name);
    }

    /** 清空所有工具（内置的 {@code submit_plan} 不受影响）。 */
    public static void clearTools() {
        YumoAiTools.clear();
    }

    // ================================================================== 拍照

    /**
     * 拍一张当前画面：读主渲染目标、翻转、按长边最多 1024px 缩放、编码成 PNG。
     *
     * <p><b>只在客户端线程调</b>（渲染线程）。失败返回 {@code null}，不抛异常。</p>
     */
    public static byte[] captureScreenshotPng() {
        if (!isClient()) {
            return null;
        }
        return YumoAiScreenshot.capturePng();
    }

    /**
     * 发一张截图 + 一句话给 AI 看。
     *
     * <p>组一条 user 消息：{@code image} 块（base64 PNG）+ {@code text} 块
     * （说话内容 + 换行 + {@code extraContext}）。{@code extraContext} 可以塞坐标、天数、
     * 选中实体这类世界信息，也可以传 {@code null} / 空串。</p>
     *
     * <p>聊天栏里显示的是<b>照片缩略图</b>加玩家自己写的那句话：{@code text} 是玩家的话，
     * 空着就只显示照片；{@code extraContext} 只发给模型，永远不进聊天栏和历史（G-AICORE-46）。
     * 照片写到面板目录下（{@code apricity/yumoai/ai/photos/}），重开面板、重建日志都还在；
     * 写盘失败时退化成纯文字气泡，不影响这次对话。</p>
     *
     * <p><b>模型看不了图时降级，不拦人：</b>截图照常落盘、聊天栏照常显示照片气泡，
     * 底部状态行给一句人话说明，请求本身照发 —— 只是消息体里不带图，
     * 而是「拍了一张截图但当前模型看不了图」+ 玩家原话 + 本轮上下文。
     * 历史里同样留着照片条目，换上有视觉的模型以后还能回看。</p>
     *
     * <p>引擎到底能不能看图由 {@link #canSeeImages()} 那边的判定说了算
     * （问引擎 {@code /props}，缓存到下次重启）。</p>
     *
     * @param text         玩家自己写的话，可以为空（只显示照片）
     * @param png          {@link #captureScreenshotPng()} 的返回值
     * @param extraContext 玩法模组补充的世界信息，可以为空
     * @param callbacks    回调；传 {@code null} 也可以
     */
    public static ChatHandle sendPhoto(String text, byte[] png, String extraContext, ChatCallbacks callbacks) {
        return sendPhoto(text, png, extraContext, PhotoAim.none(), callbacks);
    }

    /**
     * 同 {@link #sendPhoto(String, byte[], String, ChatCallbacks)}，额外带上这张照片拍的是哪儿。
     *
     * <p>坐标会进 {@link ChatTurn}，注册的 {@link ContextSource} 按它决定要不要描述那块地形。
     * 默认聊天面板的拍照按钮走的是这一条；模组没有坐标就传 {@link PhotoAim#none()}。</p>
     *
     * @param aim 取景坐标，{@code null} 按「没打到地面」算
     */
    public static ChatHandle sendPhoto(String text, byte[] png, String extraContext, PhotoAim aim,
                                       ChatCallbacks callbacks) {
        ChatCallbacks cb = callbacks == null ? new ChatCallbacks() { } : callbacks;
        if (!isClient()) {
            cb.onError("AI 对话只能在客户端用，服务端没有界面也没有引擎。");
            return CancelledHandle.INSTANCE;
        }
        if (png == null || png.length == 0) {
            cb.onError("截图没拍到，再试一次。");
            return CancelledHandle.INSTANCE;
        }
        String userText = text == null ? "" : text.trim();
        String mmproj = YumoAiConfig.engineMmproj();
        if (mmproj != null && !mmproj.isBlank() && isReady()) {
            // 引擎刚起来 / 刚换过节点时补问一次；问完之前按「看不了图」走降级，不误发图。
            VisionCapability.ensureProbed(YumoAiRuntime.baseUrl(), YumoAiRuntime.nodeKey(), true);
        }
        boolean degraded = YumoAiClient.photoGuardMessage(mmproj) != null;
        // 不管能不能看图，PNG 都先落到面板目录下：聊天栏靠路径画 <img>，降级了也照样显示。
        String imagePath = PhotoStore.save(YumoAiRuntime.gameDir(), png,
                PhotoStore.referencedPaths(YumoAiSession.history().snapshot()));
        YumoAiUi.noteUserSent(userText, imagePath);
        if (degraded) {
            // 走状态行那条通道：不写历史、不写错误框，请求还在正常跑。
            YumoAiUi.notePhotoDegraded(degradedNotice(imagePath));
        }
        return YumoAiClient.sendPhoto(userText, png, extraContext, imagePath, wrapCallbacks(cb),
                aim == null ? PhotoAim.none() : aim);
    }

    /**
     * 由客户端本帧画面拍一张 PNG，拍照流程内部用（截图前会先把取景框藏起来）。
     *
     * <p>和 {@link #captureScreenshotPng()} 是同一张图，只是差一个「别把取景框拍进去」的时机。</p>
     */

    /**
     * 降级时给玩家的那句话：截图存没存下、第几张、模型那边收到了什么。
     *
     * @param imagePath 落盘路径；空串表示这张没存下（磁盘满了 / 没权限）
     */
    static String degradedNotice(String imagePath) {
        boolean saved = imagePath != null && !imagePath.isBlank();
        if (!saved) {
            return "当前模型看不了图，截图也没存下，就把你说的这句话发过去了。";
        }
        return "当前模型看不了图，截图已存下（第 " + PhotoStore.savedCount()
                + " 张）；已经把画面描述和你说的话一起发过去了。";
    }

    /**
     * 当前引擎能不能看图 —— 给界面用（比如按钮上标个提示），<b>不是门禁</b>。
     *
     * <p>没就绪、没查到、模型确实没视觉，一律返回 {@code false}。可以在客户端线程直接调。</p>
     */
    public static boolean canSeeImages() {
        return isReady() && VisionCapability.canSeeImages();
    }

    // ================================================================== 计划协议

    /**
     * 设置计划监听器（新写法，参数用 {@link com.yumo233.yumoai.api.ApiPlanListener}）。
     *
     * <p>语义和下面的 {@link #setPlanListener(PlanListener)} 一模一样，只是类型换成了对外那套。
     * 新代码用本方法；老的 {@code setPlanListener} 原样保留，老 addon 不用改。传 {@code null} 取消监听。</p>
     *
     * <p>没挂在 {@code setPlanListener} 这个名字上，是因为两个监听接口互不相干，
     * 同名重载会让 {@code setPlanListener(null)} 变成有歧义、老 addon 反而编不过。</p>
     */
    public static void setApiPlanListener(com.yumo233.yumoai.api.ApiPlanListener listener) {
        // 旧 setPlanListener 在下面，别删
        if (listener == null) {
            setPlanListener((PlanListener) null);
            return;
        }
        setPlanListener((PlanListener) plan -> listener.onPlan(plan));
    }

    /**
     * 设置计划监听器：设了之后模型多一个内置工具 {@code submit_plan}，
     * 它把结构化计划交出来时回调 {@link PlanListener#onPlan(AiPlan)}。
     *
     * <p>传 {@code null} 取消监听，{@code submit_plan} 也随之消失。
     * 内置聊天界面会同时把计划画成确认卡片，玩家点「就这么干」的动作走
     * {@link #setPlanConfirmHandler(Consumer)}。</p>
     */
    public static void setPlanListener(PlanListener listener) {
        YumoAiTools.setPlanListener(listener);
    }

    /**
     * 设置「就这么干」处理方（新写法，参数用 {@link com.yumo233.yumoai.api.ApiPlan}）。
     *
     * <p>语义和下面的 {@link #setPlanConfirmHandler(Consumer)} 一模一样，只是类型换成了对外那套。
     * 新代码用本方法；老的 {@code setPlanConfirmHandler} 原样保留，老 addon 不用改。传 {@code null} 取消。</p>
     *
     * <p>为什么不做成同名重载：{@code Consumer<AiPlan>} 与 {@code Consumer<ApiPlan>} 擦除后是同一个签名，
     * 并存 javac 直接报 name clash；而放宽成 {@code Consumer<? super ApiPlan>} 又会把老写法
     * {@code Consumer<AiPlan>} 挡在门外（{@code AiPlan} 是子类型，不是 super）。</p>
     */
    public static void setApiPlanConfirmHandler(Consumer<com.yumo233.yumoai.api.ApiPlan> handler) {
        // 旧的 setPlanConfirmHandler 在下面，别删
        if (handler == null) {
            YumoAiTools.setPlanConfirmHandler(null);
            return;
        }
        YumoAiTools.setPlanConfirmHandler(handler::accept);
    }

    /**
     * 设置「就这么干」处理方：玩家在计划卡片上点确认时，把那份 {@link AiPlan} 原样交给它。
     *
     * <p>模组在这里真正执行计划（发命令、改世界都行）。在客户端线程上同步调用，
     * 抛异常会被记日志吞掉，不影响界面。传 {@code null} 取消，取消后点确认不会有任何动作。</p>
     */
    public static void setPlanConfirmHandler(Consumer<AiPlan> handler) {
        YumoAiTools.setPlanConfirmHandler(handler);
    }

    // ================================================================== 工具过程

    /**
     * 设置工具过程观察者：模型调工具时，前后各回调一次，方便把「在查什么」摊给玩家看。
     *
     * <p>全局只有一个，后设置的覆盖先设置的；传 {@code null} 取消。
     * 没设置时工具执行路径和 1.1.1 完全一致，不会有任何多余回调。</p>
     */
    public static void setToolObserver(ToolObserver observer) {
        YumoAiTools.setToolObserver(observer);
    }

    // ================================================================== 世界上下文

    /**
     * 设置世界状态钩子：每次发请求前调用一次，把返回的文本作为独立段落
     * 拼在系统提示词后面（标题「## 当前世界状态（每轮刷新，不是历史）」）。
     *
     * <p>这段文本不进对话历史（{@link #historyTurns()} 不变），下一轮会重新取，
     * 所以可以放心每轮都塞最新的局势。钩子抛异常或返回空文本时这一段直接跳过，对话照常发。</p>
     *
     * <p>这个 {@code default} 来源全局只有一个，后设置的覆盖先设置的；传 {@code null} 取消。
     * 注意这里有个同名老方法 {@link #setContextProvider(ContextProvider)}，要取消时请写成
     * {@code setContextProvider((java.util.function.Supplier<String>) null)} 以免歧义。
     * 多个模组各注入各的，用 {@link #registerContextSource(ContextSource)}。</p>
     */
    @Deprecated
    public static void setContextProvider(Supplier<String> provider) {
        YumoAiSession.setContextProvider(provider);
    }

    // ================================================================== 界面

    /** 打开默认聊天面板（和按 V 是同一个）。不需要默认界面的模组不用调。 */
    public static void openChatScreen() {
        if (isClient()) {
            YumoAiUi.openChat();
        }
    }

    /** 关掉聊天面板（如果开着）。 */
    public static void closeChatScreen() {
        if (isClient()) {
            YumoAiUi.closeChat();
        }
    }

    /**
     * 显示 / 隐藏左下角只读 HUD。
     *
     * <p>只影响这一局的显示，不改配置文件；要长期生效请改 {@code hud.enabled}。</p>
     */
    public static void setHudVisible(boolean visible) {
        if (isClient()) {
            YumoAiUi.setHudVisible(visible);
        }
    }

    /** HUD 现在是不是显示着。 */
    public static boolean isHudVisible() {
        return isClient() && YumoAiUi.isHudVisible();
    }

    // ================================================================== 内部

    private static boolean isClient() {
        return FMLEnvironment.dist.isClient();
    }

    /** 服务端 / 非客户端环境下 {@link #chat} 返回的空句柄。 */
    private enum CancelledHandle implements ChatHandle {
        INSTANCE;

        @Override
        public void cancel() {
        }

        @Override
        public boolean isCancelled() {
            return true;
        }

        @Override
        public boolean isDone() {
            return true;
        }
    }
}