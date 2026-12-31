package com.yumo233.yumoai.ui;

import com.sighs.apricityui.element.AbstractText;
import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.style.Text;
import com.yumo233.yumoai.client.voice.VoiceController;
import com.yumo233.yumoai.client.voice.VoiceController.State;
import java.util.List;
import net.minecraft.client.Minecraft;

/** 与当前聊天文档同寿命。所有控件和草稿只在客户端线程访问。 */
final class VoiceComposer {
    private static VoiceComposer current;
    private final Document doc;
    private final AbstractText field;
    private final Element voice, tail;
    private final Canvas canvas;
    private final VoiceWaveform wave = new VoiceWaveform();
    private VoiceDraft draft;
    private String displayed;
    private long nextPaint;

    private VoiceComposer(Document doc, AbstractText field, Element voice, Element tail, Canvas canvas) {
        this.doc = doc;
        this.field = field;
        this.voice = voice;
        this.tail = tail;
        this.canvas = canvas;
        voice.addEventListener("click", e -> {
            e.preventDefault();
            if (current == this) toggle();
        });
        tail.addEventListener("click", e -> {
            e.preventDefault();
            if (current == this && draft != null) adopt();
        });
    }

    static void bind(Document doc) {
        current = null;
        Element voice = doc.getElementById("ya-voice");
        Element tail = doc.getElementById("ya-tail");
        if (voice != null && tail != null && doc.getElementById("ya-input") instanceof AbstractText field
                && doc.getElementById("ya-wave") instanceof Canvas canvas) {
            current = new VoiceComposer(doc, field, voice, tail, canvas);
        }
    }

    static void clear() {
        if (current == null) return;
        current.draft = null;
        current.tail.setInlineStyleProperty("display", "none");
    }

    static void unbind() {
        current = null;
    }

    private void toggle() {
        if (VoiceController.state() == State.IDLE) {
            clear();
            displayed = java.util.Objects.toString(field.getValue(), "");
            int start = field.getSelectionStart(), end = field.getSelectionEnd();
            draft = new VoiceDraft(displayed, Math.min(start, end), Math.max(start, end));
            wave.reset();
            nextPaint = 0;
        }
        VoiceController.toggle(this::state, text -> update(text, false), result -> update(result.text(), true), result -> {
            if (current != this || !doc.isActive() || draft == null) return;
            if (!draft.manual() && !ChatMemoryPanel.isOpen(doc)) field.focus();
            if (draft.candidate().isEmpty()) draft = null;
            UiPages.showVoiceMessage(result.ok() ? "听写完成，可编辑后发送。" : result.error());
        });
    }

    private void state(State state) {
        if (current != this) return;
        boolean recording = state == State.RECORDING;
        voice.setTextContent(recording ? "停止" : state == State.IDLE ? "语音" : "识别中");
        canvas.setInlineStyleProperty("display", recording ? "block" : "none");
        if (recording) voice.getClassList().add("recording");
        else voice.getClassList().remove("recording");
        for (String id : List.of("ya-send", "ya-photo", "ya-voice")) {
            Element button = doc.getElementById(id);
            if (button == null) continue;
            if (state == State.IDLE || (button == voice && recording)) button.removeAttribute("disabled");
            else button.setAttribute("disabled", "true");
        }
        ChatTranscriptView.setStatus(doc, ChatSessionController.statusText);
    }

    static void takeOver() {
        if (current == null || current.draft == null) return;
        current.draft.takeOver();
        if (VoiceController.state() == State.RECORDING) current.toggle();
    }

    static void checkEdit() {
        if (current == null || current.draft == null || java.util.Objects.equals(current.displayed, current.field.getValue())) return;
        takeOver();
        current.displayed = current.field.getValue();
        current.refreshTail();
    }

    private void write(String value, int cursor) {
        displayed = value;
        field.setValue(value);
        field.setSelectionRange(cursor, cursor, "none");
        ChatSessionController.draftInput = value;
    }

    private void update(String text, boolean confirmed) {
        if (current != this || draft == null || !doc.isActive()) return;
        checkEdit();
        draft.update(text, confirmed);
        if (!draft.manual()) write(draft.text(), draft.cursor());
    }

    private void refreshTail() {
        if (VoiceController.state() != State.IDLE || draft.candidate().isEmpty()) return;
        tail.setTextContent(draft.replacement(field.getValue()) == null ? "复制末句" : "替换末句");
        tail.setInlineStyleProperty("display", "block");
        tail.setAttribute("title", draft.candidate());
    }

    static String status(String normal) {
        if (current == null || current.draft == null || VoiceController.state() != State.IDLE
                || current.draft.candidate().isEmpty()) return normal;
        current.refreshTail();
        return "末句候选 · " + current.draft.candidate();
    }

    private void adopt() {
        String replacement = draft.replacement(field.getValue());
        if (replacement == null) Minecraft.getInstance().keyboardHandler.setClipboard(draft.candidate());
        else write(replacement, draft.cursor() + replacement.length() - draft.text().length());
        clear();
        UiPages.showVoiceMessage(replacement == null ? "已复制末句，可粘贴到需要的位置。" : "已替换末句。");
        field.focus();
    }

    static void frame() {
        if (current == null || current.draft == null) return;
        checkEdit();
        if (VoiceController.state() == State.RECORDING) current.paint();
    }

    private void paint() {
        long now = net.minecraft.Util.getMillis();
        wave.sample(now, VoiceController.latestLevel());
        if (now < nextPaint) return;
        nextPaint = now + 32;
        int w = canvas.getWidth(), h = canvas.getHeight();
        int ink = Text.getFontColor(field);
        canvas.renderOperation(g -> wave.paint(g, w, h, canvas.getBitmapWidth(), canvas.getBitmapHeight(), ink));
    }
}
