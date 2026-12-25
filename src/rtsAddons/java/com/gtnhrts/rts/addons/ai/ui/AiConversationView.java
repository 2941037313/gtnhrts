package com.gtnhrts.rts.addons.ai.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Bounded page view over append-only messages; streaming appends do not spawn threads or touch world. */
public final class AiConversationView {
    public static final int DEFAULT_PAGE_SIZE = 40;
    private final List<AiMessageView> messages = new ArrayList<>(); private final int pageSize; private int page;
    public AiConversationView(int pageSize) { if (pageSize < 1) throw new IllegalArgumentException("pageSize"); this.pageSize = pageSize; }
    public AiConversationView() { this(DEFAULT_PAGE_SIZE); }
    public synchronized void append(AiMessageView m) { messages.add(Objects.requireNonNull(m)); page = Math.max(0, pageCount() - 1); }
    public synchronized boolean appendChunk(String messageId, String chunk) {
        for (int i = messages.size() - 1; i >= 0; i--) if (messages.get(i).id().equals(messageId)) { AiMessageView m = messages.get(i); if (!m.partial()) return false; messages.set(i, m.appendPartial(chunk)); return true; }
        return false;
    }
    public synchronized boolean finish(String messageId, boolean cancelled) { for (int i = messages.size() - 1; i >= 0; i--) if (messages.get(i).id().equals(messageId)) { AiMessageView m = messages.get(i); if (!m.partial()) return false; messages.set(i, m.finish(cancelled)); return true; } return false; }
    public synchronized int pageCount() { return Math.max(1, (messages.size() + pageSize - 1) / pageSize); }
    public synchronized int page() { return page; }
    public synchronized boolean setPage(int requested) { int p = Math.max(0, Math.min(requested, pageCount() - 1)); boolean changed = p != page; page = p; return changed; }
    public synchronized List<AiMessageView> visible() { int from = page * pageSize; int to = Math.min(messages.size(), from + pageSize); return List.copyOf(messages.subList(from, to)); }
    public synchronized int size() { return messages.size(); }
    public synchronized List<AiMessageView> all() { return List.copyOf(messages); }
    public synchronized String longTextPage(String text, int pageChars, int index) { String s = text == null ? "" : text; if (pageChars < 1) throw new IllegalArgumentException("pageChars"); int from = Math.max(0, Math.min(index, Math.max(0, (s.length() - 1) / pageChars))) * pageChars; return s.substring(from, Math.min(s.length(), from + pageChars)); }
}
