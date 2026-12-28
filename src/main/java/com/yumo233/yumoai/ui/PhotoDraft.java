package com.yumo233.yumoai.ui;

import java.util.ArrayList;
import java.util.List;

import com.yumo233.yumoai.PhotoAttachment;

/** 在本次游戏会话内保留草稿，收到回复前保留一份可重试的附件。 */
final class PhotoDraft {
    static final int LIMIT = PhotoAttachment.MAX_PER_MESSAGE;
    private final List<PhotoAttachment> photos = new ArrayList<>();
    private List<PhotoAttachment> sending = List.of();
    private String sentText = "";

    List<PhotoAttachment> photos() { return List.copyOf(photos); }
    boolean full() { return photos.size() >= LIMIT; }
    boolean empty() { return photos.isEmpty(); }

    boolean add(PhotoAttachment photo) {
        if (full() || !sending.isEmpty()) return false;
        photos.add(photo);
        return true;
    }

    boolean remove(PhotoAttachment photo) { return photos.remove(photo); }

    /** 其他模组也能直接发图，只有本条草稿被接收时才清空输入框。 */
    boolean accepted(String text, List<String> paths) {
        if (photos.isEmpty() || !paths.equals(photos.stream().map(PhotoAttachment::imagePath).toList())) return false;
        sending = List.copyOf(photos);
        sentText = text;
        photos.clear();
        return true;
    }

    String failed() {
        if (sending.isEmpty()) return null;
        photos.addAll(sending);
        String caption = sentText;
        finished();
        return caption;
    }

    void finished() {
        sending = List.of();
        sentText = "";
    }

    void clear() {
        photos.clear();
        finished();
    }
}
