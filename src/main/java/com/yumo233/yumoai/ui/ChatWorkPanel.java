package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.event.KeyEvent;
import org.lwjgl.glfw.GLFW;
import static com.yumo233.yumoai.ui.ToolCallLog.esc;

/** 宿主按状态变化发布不可变快照。未接入的宿主不显示入口。 */
public final class ChatWorkPanel {
    public enum Tone { NORMAL, PRIMARY, CAUTION }
    public record Action(String label, Tone tone, Supplier<String> perform) {
        public Action(String label, Supplier<String> perform) { this(label, Tone.NORMAL, perform); }
    }
    public record Item(String title, String detail, List<Action> actions) {
        public Item { actions = List.copyOf(actions); }
    }
    public record Board(String badge, String title, List<Item> items) {
        public Board { items = List.copyOf(items); }
    }
    private static Board current;
    public static void publish(Board board) { current = board; }

    private Board shown;
    private Document doc;
    private boolean open;
    boolean open() { return open; }

    void frame(Document next) {
        if (next == null || !next.isActive() || next.getElementById("ya-work-open") == null) return;
        boolean changed = doc != next;
        if (changed) {
            doc = next;
            bind("ya-work-open", () -> {
                if (current == null || open) return;
                PlanPanelController.captureChatDraft();
                open = true;
                render();
                element("ya-work-back").focus();
            });
            bind("ya-work-back", this::back);
        }
        if (changed || shown != current) {
            shown = current;
            Element entry = element("ya-work-open");
            entry.setInlineStyleProperty("display", shown == null ? "none" : "flex");
            if (shown != null) entry.setTextContent(shown.badge());
            if (shown == null) back();
            else if (open) render();
            doc.markHitTestDirtyAll();
        }
    }

    void back() {
        if (!open) return;
        open = false;
        doc.body.getClassList().remove("ya-show-work");
        doc.markHitTestDirtyAll();
        element("ya-input").focus();
    }

    private void render() {
        Board board = current;
        doc.body.getClassList().add("ya-show-work");
        element("ya-work-title").setTextContent(board.title());
        element("ya-work-note").setTextContent("");
        StringBuilder html = new StringBuilder();
        List<Action> actions = new ArrayList<>();
        for (Item row : board.items()) {
            html.append("<div class='ya-work-row'><div class='ya-work-heading'>").append(esc(row.title()))
                .append("</div><div class='ya-memory-text'>").append(esc(row.detail())).append("</div>");
            if (!row.actions().isEmpty()) {
                html.append("<div class='ya-work-actions'>");
                for (Action a : row.actions()) {
                    html.append("<button type='button' class='button ya-memory-button ya-task-")
                        .append(a.tone().name().toLowerCase(java.util.Locale.ROOT)).append("' id='ya-task-")
                        .append(actions.size()).append("'>").append(esc(a.label())).append("</button>");
                    actions.add(a);
                }
                html.append("</div>");
            }
            html.append("</div>");
        }
        element("ya-work-list").setInnerHTML(html.toString());
        for (int i = 0; i < actions.size(); i++) {
            Action a = actions.get(i);
            bind("ya-task-" + i, () -> {
                if (!open || board != current) return;
                String result = a.perform().get();
                if (doc.isActive()) element("ya-work-note").setTextContent(result);
            });
        }
        doc.markHitTestDirtyAll();
    }

    private Element element(String id) { return doc.getElementById(id); }
    private void bind(String id, Runnable run) {
        Document owner = doc;
        Element button = element(id);
        button.addEventListener("click", e -> {
            e.preventDefault();
            if (owner == doc && owner.isActive() && element(id) == button) run.run();
        });
        button.addEventListener("keydown", e -> {
            if (e instanceof KeyEvent key && !key.repeat && owner == doc && owner.isActive()
                    && element(id) == button && (key.keyCode == GLFW.GLFW_KEY_ENTER
                    || key.keyCode == GLFW.GLFW_KEY_KP_ENTER || key.keyCode == GLFW.GLFW_KEY_SPACE)) {
                e.preventDefault();
                run.run();
            }
        });
    }
}
