package com.yumo233.yumoai.core;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.anthropic.models.messages.Base64ImageSource;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.TextBlockParam;
import com.yumo233.yumoai.ChatTurn;
import com.yumo233.yumoai.PhotoAim;
import com.yumo233.yumoai.PhotoAttachment;
import com.yumo233.yumoai.YumoAiMod;
import com.yumo233.yumoai.config.YumoAiConfig;
import com.yumo233.yumoai.model.NodeStatus;

/** 把一次拍照请求装配成 {@code MessageParam}（含降级文案）。 */
final class PhotoTurnBuilder {

    private PhotoTurnBuilder() {
    }

    static YumoAiClient.Request sendPhotos(String text, List<PhotoAttachment> photos, String extraContext,
                                          YumoAiClient.Listener listener, Consumer<List<String>> onStarted,
                                          Supplier<NodeStatus> nodeSelector) {
        if (photos == null || photos.isEmpty() || photos.size() > PhotoAttachment.MAX_PER_MESSAGE) {
            return reject(listener, "一次可以发送 1 到 4 张截图。");
        }
        List<PhotoAttachment> attachments = new ArrayList<>(photos);
        for (PhotoAttachment photo : attachments) {
            if (photo == null || photo.png() == null || photo.png().length == 0) {
                return reject(listener, "有截图没有拍到，请重新拍摄后再发。");
            }
            if (photo.imagePath() == null || photo.imagePath().isBlank()) {
                return reject(listener, "有截图没有保存，请重新拍摄后再发。");
            }
        }
        NodeStatus node = nodeSelector.get();
        if (node == null || !node.available()) {
            return reject(listener, "当前没有可用模型，无法发送图片。");
        }
        VisionCapability.State vision = VisionCapability.probeFor(node);
        if (vision != VisionCapability.State.YES) {
            return reject(listener, vision == VisionCapability.State.NO
                    ? "当前模型不支持看图，请切换到支持图片的模型。"
                    : "还未确认当前模型的视觉能力，请稍后重试。");
        }

        PromptComposer.UserTurn turn;
        try {
            turn = photosTurn(text, attachments, extraContext);
        } catch (RuntimeException e) {
            YumoAiMod.LOGGER.warn("[yumoai-ai] 组装截图消息失败", e);
            return reject(listener, "截图处理失败，再试一次。");
        }
        YumoAiClient.Request request = ConversationRunner.submitToNode(turn, node, listener);
        onStarted.accept(turn.imagePaths());
        return request;
    }

    private static YumoAiClient.Request reject(YumoAiClient.Listener listener, String reason) {
        YumoAiClient.Request request = new YumoAiClient.Request();
        request.markDone();
        YumoAiClient.onClient(() -> listener.onError(reason));
        return request;
    }

    static PromptComposer.UserTurn photosTurn(String text, List<PhotoAttachment> attachments, String extraContext) {
        String userText = text == null ? "" : text;
        List<String> paths = attachments.stream().map(PhotoAttachment::imagePath).toList();
        MessageParam message = buildPhotosMessage(userText, attachments, extraContext);
        StringBuilder aims = new StringBuilder();
        if (attachments.size() > 1) {
            for (int i = 0; i < attachments.size(); i++) {
                PhotoAim aim = attachments.get(i).aim();
                if (aim != null && aim.hasPoint()) {
                    aims.append("第 ").append(i + 1).append(" 张截图的取景是").append(aim.text()).append("。\n");
                }
            }
        }
        return new PromptComposer.UserTurn(userText.isBlank() ? "" : userText,
                ChatTurn.photo(attachments.getFirst().aim(), userText), message, aims.toString(), paths, true);
    }

    /**
     * 发一张截图 + 一句话。
     *
     * @param text         玩家说的话，可以为空
     * @param png          PNG 原始字节（{@code YumoAi.captureScreenshotPng()} 的返回值）
     * @param extraContext 玩法模组塞的世界信息，可以为空
     * @param listener     回调
     */
    static YumoAiClient.Request sendPhoto(String text, byte[] png, String extraContext,
                                         YumoAiClient.Listener listener) {
        return sendPhoto(text, png, extraContext, listener, YumoAiConfig.engineMmproj(), "", PhotoAim.none());
    }

    /** 带图片落盘路径的入口：聊天栏和历史都按这个路径画照片。 */
    static YumoAiClient.Request sendPhoto(String text, byte[] png, String extraContext, String imagePath,
                                         YumoAiClient.Listener listener) {
        return sendPhoto(text, png, extraContext, listener, YumoAiConfig.engineMmproj(),
                imagePath == null ? "" : imagePath, PhotoAim.none());
    }

    /** 带落盘路径 + 取景坐标的入口：默认聊天面板的拍照按钮走这条。 */
    static YumoAiClient.Request sendPhoto(String text, byte[] png, String extraContext, String imagePath,
                                         YumoAiClient.Listener listener, PhotoAim aim) {
        return sendPhoto(text, png, extraContext, listener, YumoAiConfig.engineMmproj(),
                imagePath == null ? "" : imagePath, aim == null ? PhotoAim.none() : aim);
    }

    /** 内部/单测入口：mmproj 由调用方给定，避免单测加载配置类。 */
    static YumoAiClient.Request sendPhoto(String text, byte[] png, String extraContext,
                                         YumoAiClient.Listener listener, String configuredMmproj) {
        return sendPhoto(text, png, extraContext, listener, configuredMmproj, "", PhotoAim.none());
    }

    /** 内部/单测入口：mmproj 与图片落盘路径都由调用方给定。 */
    static YumoAiClient.Request sendPhoto(String text, byte[] png, String extraContext,
                                         YumoAiClient.Listener listener,
                                         String configuredMmproj, String imagePath) {
        return sendPhoto(text, png, extraContext, listener, configuredMmproj, imagePath, PhotoAim.none());
    }

    /**
     * 最内层入口：取景坐标也一起带上（拍照流程用）。
     *
     * <p>模型看不了图时<b>不再拦截</b>：截图照旧落盘、聊天栏照旧显示照片气泡（这两步在
     * {@code YumoAi} 里），这里改成发一条纯文本请求，把「拍了一张截图但是看不了」和玩家的原话
     * 一起说清楚，而不是让玩家白拍一张。</p>
     */
    static YumoAiClient.Request sendPhoto(String text, byte[] png, String extraContext,
                                         YumoAiClient.Listener listener,
                                         String configuredMmproj, String imagePath, PhotoAim aim) {
        YumoAiClient.Request req = new YumoAiClient.Request();
        if (png == null || png.length == 0) {
            req.markDone();
            YumoAiClient.onClient(() -> listener.onError("截图没拍到，再试一次。"));
            return req;
        }
        String userText = text == null ? "" : text.trim();
        String path = imagePath == null ? "" : imagePath;
        MessageParam message;
        if (photoGuardMessage(configuredMmproj) != null) {
            // 降级：请求照发，只是消息体里不带 image 块。
            message = buildTextOnlyPhotoMessage(userText, extraContext);
        } else {
            try {
                message = buildPhotoMessage(userText, png, extraContext);
            } catch (RuntimeException e) {
                YumoAiMod.LOGGER.warn("[yumoai-ai] 组装截图消息失败", e);
                req.markDone();
                YumoAiClient.onClient(() -> listener.onError("截图处理失败，再试一次。"));
                return req;
            }
        }
        // 历史里留什么：有图就走 Entry.modelText() 补占位（界面上只显示图）；
        // 没图（落盘失败）时退回那句「发了一张截图」，至少留个文字气泡。
        String historyText = photoHistoryText(userText, path);
        PromptComposer.UserTurn turn = new PromptComposer.UserTurn(
                historyText, ChatTurn.photo(aim, userText), message, null, path);
        Consumer<PromptComposer.UserTurn> sink = YumoAiClient.PHOTO_TURN_SINK;
        if (sink != null) {
            // 单测钩子：只把这轮要发的东西交出去，不碰引擎。
            sink.accept(turn);
            req.markDone();
            return req;
        }
        return ConversationRunner.submit(turn, listener);
    }

    /**
     * 截图这一轮在历史 / 聊天栏里留的文字。
     *
     * <p>只由玩家自己说的话决定：{@code extraContext} 是发给模型的世界信息，
     * 绝不参与这里，否则聊天栏又会冒出「第几天 · 坐标」那些后台注入（G-AICORE-46）。
     * 有图时纯图条目返回空串（界面只画照片），没图才退回占位。</p>
     */
    static String photoHistoryText(String userText, String imagePath) {
        String text = userText == null ? "" : userText.trim();
        if (!text.isEmpty()) {
            return text;
        }
        return imagePath != null && !imagePath.isBlank() ? "" : YumoAiHistory.PHOTO_PLACEHOLDER;
    }

    /**
     * 这一轮会不会降级：能看图返回 {@code null}，看不了返回一句降级说明。
     *
     * <p><b>这不是拦截</b>：返回非 {@code null} 时请求照发，只是不带图（见
     * {@link #sendPhoto(String, byte[], String, YumoAiClient.Listener, String, String, PhotoAim)}）。
     * 判定源是引擎自己报的 {@link VisionCapability#state()}；{@code mmproj} 为空时连查都不用查，
     * 直接按看不了处理。</p>
     */
    static String photoGuardMessage() {
        return photoGuardMessage(YumoAiConfig.engineMmproj());
    }

    /** 内部/单测入口：按给定的 mmproj 配置判断；{@code YumoAi} 门面也走这条。 */
    static String photoGuardMessage(String mmproj) {
        if (mmproj == null || mmproj.isBlank()) {
            return VisionCapability.DEGRADED_NOTICE;
        }
        return VisionCapability.guardMessage();
    }

    /**
     * 看不了图时发出去的纯文本 user 消息：说清「拍了但看不了」+ 玩家原话 + 本轮上下文。
     *
     * <p>不带 image 块 —— 模型看不见，塞进去只会换来一个 500 或者一段瞎编。</p>
     */
    static MessageParam buildTextOnlyPhotoMessage(String text, String extraContext) {
        String said = text == null ? "" : text.trim();
        StringBuilder body = new StringBuilder(YumoAiClient.DEGRADED_PHOTO_PREFIX);
        body.append("玩家写的话：").append(said.isEmpty() ? "（没写别的）" : said);
        if (extraContext != null && !extraContext.isBlank()) {
            body.append('\n').append(extraContext.trim());
        }
        return MessageParam.ofUser(body.toString());
    }

    /**
     * 组一条「截图 + 说话」的 user 消息：image 块 + text 块。
     *
     * <p>text 块是「玩家说的话 + 换行 + 玩法模组给的世界信息」，都空时给一句默认的看看图。</p>
     */
    static MessageParam buildPhotoMessage(String text, byte[] png, String extraContext) {
        return buildPhotosMessage(text == null ? "" : text.trim(),
                List.of(new PhotoAttachment(png, null, PhotoAim.none())), extraContext);
    }

    private static MessageParam buildPhotosMessage(String text, List<PhotoAttachment> attachments, String extraContext) {
        String body = text;
        if (extraContext != null && !extraContext.isBlank()) {
            body = body.isBlank() ? extraContext.trim() : body + "\n" + extraContext.trim();
        }
        if (body.isBlank()) {
            body = attachments.size() == 1 ? "看看这张截图，说说看到了什么。" : "看看这些截图，说说看到了什么。";
        }
        List<ContentBlockParam> blocks = new ArrayList<>(attachments.size() + 1);
        for (PhotoAttachment photo : attachments) {
            Base64ImageSource source = Base64ImageSource.builder()
                    .data(Base64.getEncoder().encodeToString(photo.png()))
                    .mediaType(Base64ImageSource.MediaType.IMAGE_PNG)
                    .build();
            blocks.add(ContentBlockParam.ofImage(source));
        }
        blocks.add(ContentBlockParam.ofText(TextBlockParam.of(body)));
        return MessageParam.ofUserOfContentBlockParams(blocks);
    }
}
