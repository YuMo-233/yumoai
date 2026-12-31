package com.yumo233.yumoai.ui;

/** 只拥有插入点到当前语音段末尾的文字。接管后不再自动改动输入框。 */
final class VoiceDraft {
    private String prefix;
    private final String suffix;
    private String preview = "";
    private String candidate = "";
    private boolean manual;

    VoiceDraft(String value, int start, int end) {
        prefix = value.substring(0, start);
        suffix = value.substring(end);
    }

    void takeOver() { manual = true; }
    boolean manual() { return manual; }
    String text() { return prefix + preview + suffix; }
    int cursor() { return prefix.length() + preview.length(); }
    String candidate() { return candidate.equals(preview) ? "" : candidate; }

    void update(String text, boolean confirmed) {
        if (manual) {
            if (confirmed) candidate += text;
        } else if (confirmed) {
            prefix += text;
            preview = "";
        } else {
            preview = text;
        }
    }

    // 按原句边界定位，不能靠标点猜测。修改了前后文或新增一句时只允许复制。
    String replacement(String value) {
        if (candidate().isEmpty() || !value.startsWith(prefix) || !value.endsWith(suffix)
                || value.length() < prefix.length() + suffix.length()) return null;
        String edited = value.substring(prefix.length(), value.length() - suffix.length());
        if (!edited.equals(preview) && (preview.isEmpty() || edited.isEmpty()
                || edited.matches("(?s).*[。！？!?\n].+"))) return null;
        return prefix + candidate + suffix;
    }
}
