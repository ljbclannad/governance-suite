package com.lx.governance.aichat.stream;

public class MarkdownStreamNormalizer {
    private final StringBuilder pending = new StringBuilder();

    public String onChunk(String chunk) {
        if (chunk == null || chunk.isEmpty()) return "";
        pending.append(chunk);
        ParseState st = analyze(pending, false);
        int pos = st.lastSafePos();
        if (pos <= 0) {
            // 尚未退出未闭合状态：仅当处于加粗内且已遇到句末/换行边界时主动补全 ** 先行吐出，其余继续缓冲
            if (!st.inBold() || st.boldAutoClosePos() <= 0) return "";
            String out = pending.substring(0, st.boldAutoClosePos()) + "**";
            pending.delete(0, st.boldAutoClosePos());
            return out;
        }
        // 仅向下游吐出最后一个完整语法闭合点之前的文本，将末尾残余符号留在 pending 中
        String out = pending.substring(0, pos);
        pending.delete(0, pos);
        return out;
    }

    public String finish() {
        if (pending.isEmpty()) return "";
        // 流结束时按由外到内的嵌套顺序强行闭合仍未收尾的 Markdown 标记，保证最终文档结构合法
        ParseState st = analyze(pending, true);
        StringBuilder out = new StringBuilder(pending);
        if (st.inCodeFence()) out.append("\n```");
        if (st.linkUrlOpen()) out.append(')');
        if (st.linkTextDepth() > 0) out.append("]".repeat(st.linkTextDepth()));
        if (st.inInlineCode()) out.append('`');
        if (st.inBold()) out.append("**");
        pending.setLength(0);
        return out.toString();
    }

    private ParseState analyze(CharSequence text, boolean end) {
        boolean inBold = false, inInline = false, inFence = false, linkOpen = false;
        int linkDepth = 0, safePos = 0, boldClose = 0, i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '`') {
                int run = countRun(text, i, '`');
                if (!end && i + run == text.length()) break;
                if (!inInline && run >= 3 && ((run / 3) & 1) == 1) inFence = !inFence;
                else if (!inFence && run == 1) inInline = !inInline;
                i += run;
                if (isSafe(inBold, inInline, inFence, linkDepth, linkOpen)) safePos = i;
                continue;
            }
            if (inFence) { i++; continue; }
            if (c == '*') {
                int run = countRun(text, i, '*');
                if (!end && i + run == text.length()) break;
                if (run >= 2 && ((run / 2) & 1) == 1) inBold = !inBold;
                i += run;
                if (isSafe(inBold, inInline, inFence, linkDepth, linkOpen)) safePos = i;
                continue;
            }
            if (!inInline) {
                if (c == '[') linkDepth++;
                else if (c == ']' && linkDepth > 0 && i + 1 < text.length() && text.charAt(i + 1) == '(') {
                    linkDepth--; linkOpen = true; i += 2;
                    if (isSafe(inBold, inInline, inFence, linkDepth, linkOpen)) safePos = i;
                    continue;
                } else if (c == ')' && linkOpen) linkOpen = false;
            }
            i++;
            if (inBold && !inInline && !inFence && linkDepth == 0 && !linkOpen && "\n。；！？：:".indexOf(c) >= 0) boldClose = i;
            if (isSafe(inBold, inInline, inFence, linkDepth, linkOpen)) { safePos = i; boldClose = 0; }
        }
        return new ParseState(safePos, inBold, inInline, inFence, linkDepth, linkOpen, boldClose);
    }

    private static int countRun(CharSequence t, int start, char ch) {
        int i = start;
        while (i < t.length() && t.charAt(i) == ch) i++;
        return i - start;
    }

    private static boolean isSafe(boolean bold, boolean inline, boolean fence, int depth, boolean url) {
        return !bold && !inline && !fence && depth == 0 && !url;
    }

    private record ParseState(int lastSafePos, boolean inBold, boolean inInlineCode, boolean inCodeFence,
                              int linkTextDepth, boolean linkUrlOpen, int boldAutoClosePos) {}
}
