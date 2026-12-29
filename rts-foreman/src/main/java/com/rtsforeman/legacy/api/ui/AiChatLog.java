package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.ai.OpenAiCompatClient;
import com.rtsforeman.legacy.client.RtsI18n;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 纯 Java、线程安全的 AI 对话 UI 聊天消息记录器。
 *
 * <p>在 GUI 打开/关闭周期之间常驻内存，并分配单调递增的 {@link Message#id}，
 * 以便自定义 UI 干净地渲染增量滚动列表。</p>
 */
public final class AiChatLog {

    public enum Role {
        USER,
        ASSISTANT,
        TOOL_CALL,
        SYSTEM,
        ERROR
    }

    public static final class Message {
        public final long id;
        public final long timestampMs;
        public final Role role;
        public final String content;
        public final String toolName;
        public final String toolArgsJson;
        public final String toolResultJson;
        public final List<OpenAiCompatClient.ExecutedTool> executedTools;

        public Message(long id,
                       long timestampMs,
                       Role role,
                       String content,
                       String toolName,
                       String toolArgsJson,
                       String toolResultJson,
                       List<OpenAiCompatClient.ExecutedTool> executedTools) {
            this.id = id;
            this.timestampMs = timestampMs;
            this.role = role != null ? role : Role.SYSTEM;
            this.content = content != null ? content : "";
            this.toolName = toolName != null ? toolName : "";
            this.toolArgsJson = toolArgsJson != null ? toolArgsJson : "";
            this.toolResultJson = toolResultJson != null ? toolResultJson : "";
            this.executedTools = executedTools == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(executedTools));
        }
    }

    private final int maxMessages;
    private final AtomicLong seq = new AtomicLong(0L);
    private final Deque<Message> entries = new ArrayDeque<>();

    public AiChatLog(int maxMessages) {
        this.maxMessages = Math.max(16, maxMessages);
    }

    public synchronized Message append(Role role, String content) {
        return appendInternal(new Message(
                seq.incrementAndGet(),
                System.currentTimeMillis(),
                role,
                content,
                "",
                "",
                "",
                Collections.emptyList()));
    }

    public synchronized Message appendAssistant(String content, List<OpenAiCompatClient.ExecutedTool> executedTools) {
        return appendInternal(new Message(
                seq.incrementAndGet(),
                System.currentTimeMillis(),
                Role.ASSISTANT,
                content,
                "",
                "",
                "",
                executedTools));
    }

    public synchronized Message appendToolCall(String toolName, String argsJson, String resultJson) {
        String label = RtsI18n.zhEn("调用工具: ", "Tool call: ") + (toolName != null ? toolName : "?");
        return appendInternal(new Message(
                seq.incrementAndGet(),
                System.currentTimeMillis(),
                Role.TOOL_CALL,
                label,
                toolName,
                argsJson,
                resultJson,
                Collections.emptyList()));
    }

    private Message appendInternal(Message msg) {
        entries.addLast(msg);
        while (entries.size() > maxMessages) {
            entries.removeFirst();
        }
        return msg;
    }

    public synchronized List<Message> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(entries));
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized void clear() {
        entries.clear();
    }
}
