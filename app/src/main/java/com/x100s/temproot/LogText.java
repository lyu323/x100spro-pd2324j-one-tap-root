package com.x100s.temproot;

/** 写入可来自工作线程，界面只在可见帧取走增量。长度单位为 UTF-16。 */
final class LogText {
    private static final int LIMIT = 200_000;
    private static final int RETAIN = 150_000;

    static final class Update {
        final boolean replace;
        final String text;

        Update(boolean replace, String text) {
            this.replace = replace;
            this.text = text;
        }
    }

    private final StringBuilder content = new StringBuilder();
    private final Runnable requestFrame;
    private int rendered;
    private boolean visible;
    private boolean framePending;

    LogText(Runnable requestFrame) {
        this.requestFrame = requestFrame;
    }

    synchronized void append(String text) {
        if (text == null || text.isEmpty()) return;
        // 逐条执行截断，避免批量刷新改变日志窗口。大块输入只复制尾部。
        if (text.length() >= RETAIN && text.length() > LIMIT - content.length()) {
            content.setLength(0);
            content.append(text, tailStart(text), text.length());
            rendered = 0;
        } else {
            content.append(text);
            if (content.length() > LIMIT) {
                content.delete(0, tailStart(content));
                rendered = 0;
            }
        }
        scheduleIfNeeded();
    }

    /** 追加独立日志块：与已有内容换行分隔，并保证块尾换行，避免命令输出粘连。 */
    synchronized void appendBlock(String text) {
        if (text == null || text.isEmpty()) return;
        boolean needBefore = content.length() > 0
                && content.charAt(content.length() - 1) != '\n'
                && text.charAt(0) != '\n';
        boolean needAfter = text.charAt(text.length() - 1) != '\n';
        if (!needBefore && !needAfter) {
            append(text);
            return;
        }
        StringBuilder block = new StringBuilder(text.length() + 2);
        if (needBefore) block.append('\n');
        block.append(text);
        if (needAfter) block.append('\n');
        append(block.toString());
    }

    private static int tailStart(CharSequence text) {
        int start = text.length() - RETAIN;
        // 切点落在代理对中间时，跳过残留的低代理项。
        return Character.isLowSurrogate(text.charAt(start)) ? start + 1 : start;
    }

    synchronized void setVisible(boolean visible) {
        this.visible = visible;
        scheduleIfNeeded();
    }

    private void scheduleIfNeeded() {
        if (visible && !framePending && rendered < content.length()) {
            framePending = true;
            requestFrame.run();
        }
    }

    synchronized Update takeUpdate() {
        framePending = false;
        if (!visible || rendered == content.length()) return null;
        Update update = new Update(rendered == 0, content.substring(rendered));
        rendered = content.length();
        return update;
    }

    synchronized String snapshot() {
        return content.toString();
    }

    synchronized void clear() {
        content.setLength(0);
        rendered = 0;
    }
}
