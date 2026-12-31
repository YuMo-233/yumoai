package com.yumo233.yumoai.ui;

import static com.yumo233.yumoai.ui.ToolCallLog.esc;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.sighs.apricityui.element.AbstractText;
import com.sighs.apricityui.event.KeyEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.yumo233.yumoai.memory.ChatMemory;
import com.yumo233.yumoai.memory.ChatMemory.Item;

import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/** 聊天页内的记忆管理。聊天输入、消息和附件沿用正在显示的同一张文档。 */
final class ChatMemoryPanel {
    private enum View { LIST, DETAIL, EDIT, DELETE, SUMMARY }

    static final String SEARCH = "ya-memory-search";
    static final String EDITOR = "ya-memory-editor";
    private static final String BACK = "ya-memory-back";

    private Document doc;
    private long epoch;
    private List<Item> items = List.of();
    private View view = View.LIST;
    private Item selected;
    private boolean open;
    private boolean global = true;
    private boolean available;
    private boolean worldAvailable;
    private boolean error;
    private String query = "";
    private String draft = "";
    private String summary = "";
    private String feedback = "";
    private String pendingFocus;
    private double chatScroll;
    private boolean restoreChatScroll;

    static boolean isOpen(Document doc) {
        return doc != null && doc.body != null && (doc.body.getClassList().contains("ya-show-memory")
                || doc.body.getClassList().contains("ya-show-work"));
    }

    boolean isOpen() {
        return open;
    }

    void bind(Document current) {
        if (current == null || current == doc || current.getElementById(SEARCH) == null) return;
        doc = current;
        button("ya-memory-open", this::open);
        button(BACK, this::back);
        button("ya-memory-global", () -> switchScope(true));
        button("ya-memory-world", () -> switchScope(false));
        button("ya-memory-summary", this::showSummary);
        button("ya-memory-add", () -> edit(null));
        button("ya-memory-edit", () -> edit(selected));
        button("ya-memory-delete", this::askDelete);
        button("ya-memory-save", this::save);
        button("ya-memory-confirm", this::confirmDelete);
        field(SEARCH, false, () -> {
            query = value(SEARCH);
            renderList();
            element("ya-memory-list").setScrollTop(0);
        });
        field(EDITOR, true, () -> draft = value(EDITOR));
        if (open) {
            showPanel();
            setField(SEARCH, query);
            if (view == View.EDIT) setField(EDITOR, draft);
            notice(feedback, error);
            render();
            pendingFocus = view == View.EDIT ? EDITOR : view == View.LIST ? SEARCH : BACK;
        }
    }

    void beforeFrame() {
        if (open) checkContext();
    }

    void afterFrame() {
        if (doc == null || !doc.isActive()) return;
        if (pendingFocus != null) {
            element(pendingFocus).focus();
            pendingFocus = null;
        }
        if (restoreChatScroll) {
            Element log = element("ya-log");
            log.setScrollTop(Math.clamp(chatScroll, 0, Math.max(0, log.scrollHeight - log.getClientHeight())));
            restoreChatScroll = false;
        }
    }

    private void open() {
        if (open) return;
        PlanPanelController.captureChatDraft();
        chatScroll = element("ya-log").getTargetScrollTop();
        restoreChatScroll = false;
        open = true;
        epoch = ChatMemory.epoch();
        showPanel();
        resetView();
        setField(SEARCH, query);
        showList(SEARCH);
    }

    private void showPanel() {
        doc.body.getClassList().add("ya-show-memory");
        doc.markHitTestDirtyAll();
    }

    void back() {
        if (!open) return;
        notice("", false);
        switch (view) {
            case LIST -> {
                open = false;
                items = List.of();
                summary = "";
                doc.body.getClassList().remove("ya-show-memory");
                doc.markHitTestDirtyAll();
                pendingFocus = "ya-input";
                restoreChatScroll = true;
            }
            case DETAIL, SUMMARY -> showList(SEARCH);
            case EDIT, DELETE -> {
                draft = "";
                setField(EDITOR, "");
                if (selected == null) showList(SEARCH);
                else show(View.DETAIL, BACK);
            }
        }
    }

    private void resetView() {
        global = true;
        query = "";
        draft = "";
        summary = "";
        selected = null;
        notice("", false);
    }

    private boolean checkContext() {
        long current = ChatMemory.epoch();
        if (current == epoch) return true;
        epoch = current;
        resetView();
        setField(SEARCH, "");
        setField(EDITOR, "");
        notice("记忆范围已刷新，请重新选择要操作的记忆。", true);
        showList(SEARCH);
        return false;
    }

    private void switchScope(boolean nextGlobal) {
        if (view != View.LIST || !checkContext()) return;
        global = nextGlobal;
        notice("", false);
        showList(global ? "ya-memory-global" : "ya-memory-world");
    }

    private void showSummary() {
        if (view != View.LIST || !checkContext() || !worldAvailable) return;
        notice("", false);
        try {
            synchronized (ChatMemory.class) {
                if (!checkContext()) return;
                summary = ChatMemory.summary();
            }
            show(View.SUMMARY, BACK);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            report(failure);
        }
    }

    private void edit(Item item) {
        if (!checkContext() || !writable() || (view != View.LIST && view != View.DETAIL)) return;
        selected = item;
        draft = item == null ? "" : item.text();
        notice("", false);
        show(View.EDIT, EDITOR);
        setField(EDITOR, draft);
    }

    private void save() {
        if (view != View.EDIT || !checkContext() || !writable()) return;
        draft = value(EDITOR);
        try {
            String result;
            synchronized (ChatMemory.class) {
                if (!checkContext()) return;
                requireUnchangedSelection();
                result = selected == null ? ChatMemory.add(global, draft) : ChatMemory.update(selected.id(), draft);
            }
            mutationSucceeded(result);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            report(failure);
            pendingFocus = EDITOR;
        }
    }

    private void askDelete() {
        if (view != View.DETAIL || !checkContext() || !writable()) return;
        notice("", false);
        show(View.DELETE, BACK);
    }

    private void confirmDelete() {
        if (view != View.DELETE || !checkContext() || !writable()) return;
        try {
            String result;
            synchronized (ChatMemory.class) {
                if (!checkContext()) return;
                requireUnchangedSelection();
                result = ChatMemory.delete(selected.id());
            }
            mutationSucceeded(result);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            report(failure);
            pendingFocus = BACK;
        }
    }

    private void requireUnchangedSelection() {
        if (selected != null && !ChatMemory.list().contains(selected)) {
            throw new IllegalStateException("这条记忆已变更，请返回列表重新打开。");
        }
    }

    private void mutationSucceeded(String result) {
        draft = "";
        setField(EDITOR, "");
        notice(result, false);
        showList(SEARCH);
    }

    private boolean writable() {
        return available && (global || worldAvailable);
    }

    private void refreshItems() {
        try {
            synchronized (ChatMemory.class) {
                available = ChatMemory.available();
                worldAvailable = available && ChatMemory.worldAvailable();
                items = available ? ChatMemory.list() : List.of();
            }
        } catch (IllegalArgumentException | IllegalStateException failure) {
            items = List.of();
            report(failure);
        }
    }

    private void showList(String focus) {
        selected = null;
        refreshItems();
        show(View.LIST, focus);
        element("ya-memory-list").setScrollTop(0);
    }

    private void show(View next, String focus) {
        view = next;
        render();
        element("ya-memory-content").setScrollTop(0);
        pendingFocus = focus;
        doc.markHitTestDirtyAll();
    }

    private void render() {
        boolean listing = view == View.LIST;
        boolean editing = view == View.EDIT;
        boolean detail = view == View.DETAIL;
        boolean deleting = view == View.DELETE;
        visible("ya-memory-browse", listing, "flex");
        visible("ya-memory-detail", !listing, "flex");
        visible(EDITOR, editing, "block");
        visible("ya-memory-content", !editing, "flex");
        visible("ya-memory-actions", view != View.SUMMARY, "flex");
        visible("ya-memory-edit", detail && writable(), "block");
        visible("ya-memory-delete", detail && writable(), "block");
        visible("ya-memory-save", editing, "block");
        visible("ya-memory-confirm", deleting, "block");
        element(BACK).setTextContent(switch (view) {
            case LIST -> "返回聊天";
            case EDIT -> "取消编辑";
            case DELETE -> "取消删除";
            default -> "返回列表";
        });
        element("ya-memory-title").setTextContent(switch (view) {
            case LIST -> "记忆";
            case DETAIL -> "查看记忆";
            case EDIT -> selected == null ? "新增记忆" : "编辑记忆";
            case DELETE -> "删除记忆";
            case SUMMARY -> "记忆摘要";
        });
        if (listing) {
            scope("ya-memory-global", global);
            scope("ya-memory-world", !global);
            disabled("ya-memory-add", !writable());
            disabled("ya-memory-summary", !worldAvailable);
            renderList();
        } else {
            String scope = global ? "玩家偏好 · 所有对局" : "对局记忆 · 当前对局";
            element("ya-memory-context").setTextContent(switch (view) {
                case SUMMARY -> "当前对局 · 早期对话";
                case EDIT -> scope + " · 最多 300 字";
                case DELETE -> scope + "\n将永久删除下面这 1 条记忆，无法撤销。";
                default -> scope;
            });
            if (!editing) {
                String content = view == View.SUMMARY ? summary : selected.text();
                element("ya-memory-content").setInnerHTML(textBlock(
                        content == null || content.isBlank() ? "暂无摘要。" : content));
            }
        }
    }

    private void renderList() {
        List<Item> scoped = items.stream().filter(item -> item.global() == global).toList();
        String needle = query.strip().toLowerCase(Locale.ROOT);
        List<Item> matches = scoped.stream()
                .filter(item -> item.text().toLowerCase(Locale.ROOT).contains(needle)).toList();
        element("ya-memory-count").setTextContent(!available ? "进入游戏后可管理记忆。"
                : !global && !worldAvailable ? "当前对局的记忆不可写。"
                : needle.isEmpty() ? scoped.size() + " / 32 条 · 借用算力时，对方可见随请求发送的记忆" : matches.size() + " 条匹配，共 " + scoped.size() + " 条");
        StringBuilder html = new StringBuilder();
        for (int i = 0; i < matches.size(); i++) {
            html.append("<button type=\"button\" class=\"button ya-memory-button ya-memory-entry\" id=\"ya-memory-item-")
                    .append(i).append("\">").append(esc(matches.get(i).text().replace('\n', ' ').replace('\r', ' ')))
                    .append("</button>");
        }
        element("ya-memory-list").setInnerHTML(matches.isEmpty()
                ? textBlock(!available || error ? "" : needle.isEmpty() ? "暂无记忆。" : "没有找到匹配的记忆。") : html.toString());
        for (int i = 0; i < matches.size(); i++) {
            Item item = matches.get(i);
            button("ya-memory-item-" + i, () -> {
                if (view != View.LIST || !checkContext() || item.global() != global) return;
                selected = item;
                notice("", false);
                show(View.DETAIL, BACK);
            });
        }
        doc.markHitTestDirtyAll();
    }

    private static String textBlock(String content) {
        return "<div class=\"ya-memory-text\">" + esc(content) + "</div>";
    }

    private void report(RuntimeException failure) {
        String message = failure.getMessage();
        notice(message == null || message.isBlank() ? "操作失败，请重试。" : message, true);
    }

    private void notice(String message, boolean failed) {
        feedback = Objects.toString(message, "");
        error = failed;
        Element status = element("ya-memory-feedback");
        status.setTextContent(feedback);
        if (failed) status.getClassList().add("is-error");
        else status.getClassList().remove("is-error");
        visible("ya-memory-feedback", !feedback.isEmpty(), "block");
    }

    private void button(String id, Runnable action) {
        Element button = element(id);
        Document owner = doc;
        button.addEventListener("click", event -> {
            event.preventDefault();
            if (owner == doc && owner.isActive()) action.run();
        });
        button.addEventListener("keydown", event -> {
            if (!(event instanceof KeyEvent key) || owner != doc || !owner.isActive()) return;
            if (open && key.keyCode == GLFW.GLFW_KEY_ESCAPE) {
                event.preventDefault();
                if (!key.repeat) back();
            } else if (isEnter(key) || key.keyCode == GLFW.GLFW_KEY_SPACE) {
                event.preventDefault();
                if (!key.repeat) action.run();
            }
        });
    }

    private void field(String id, boolean multiline, Runnable onInput) {
        if (!(element(id) instanceof AbstractText field)) return;
        field.addEventListener("mousedown", event -> field.focus(), false);
        field.addEventListener("input", event -> onInput.run(), false);
        field.addEventListener("keydown", event -> {
            if (!(event instanceof KeyEvent key) || !open) return;
            if (key.keyCode == GLFW.GLFW_KEY_ESCAPE) {
                event.preventDefault();
                if (!key.repeat) back();
            } else if (isEnter(key)) {
                event.preventDefault();
                if (multiline) field.insertText("\n");
            } else if ((key.keyCode == GLFW.GLFW_KEY_V && (key.controlKey || key.metaKey))
                    || (key.keyCode == GLFW.GLFW_KEY_INSERT && key.shiftKey)) {
                event.preventDefault();
                field.insertText(Minecraft.getInstance().keyboardHandler.getClipboard(), "insertFromPaste");
            }
        }, false);
    }

    private static boolean isEnter(KeyEvent key) {
        return key.keyCode == GLFW.GLFW_KEY_ENTER || key.keyCode == GLFW.GLFW_KEY_KP_ENTER;
    }

    private Element element(String id) {
        return doc.getElementById(id);
    }

    private String value(String id) {
        return Objects.toString(element(id).getValue(), "");
    }

    private void setField(String id, String value) {
        Element input = element(id);
        input.setValue(value);
        if (input instanceof AbstractText field) field.setSelectionRange(value.length(), value.length(), "none");
    }

    private void scope(String id, boolean selectedScope) {
        Element button = element(id);
        button.setAttribute("aria-pressed", Boolean.toString(selectedScope));
        if (selectedScope) button.getClassList().add("is-selected");
        else button.getClassList().remove("is-selected");
    }

    private void visible(String id, boolean shown, String display) {
        element(id).setInlineStyleProperty("display", shown ? display : "none");
    }

    private void disabled(String id, boolean disabled) {
        if (disabled) element(id).setAttribute("disabled", "true");
        else element(id).removeAttribute("disabled");
    }
}
