package com.github.cocosoys.mc.webgame.shttp;

import com.github.cocosoys.mc.soyshttpovermc.web.WebRegistry;

import java.util.Set;

/**
 * 页面登记条目的 tag 打标工具。
 *
 * <p>{@code CloudClientPages}、{@code WebGameClientPages}、{@code GameHubPages} 各自复制了一份
 * 逐行相同的 {@code tag(Set)} / {@code tag(Entry)}（用于按 {@code unregisterByTag(TAG)} 精确撤销）。
 * 这里收口成一份，行为完全一致（null 安全、幂等）。</p>
 */
final class PageTags {

    private PageTags() {
    }

    static void tag(Set<WebRegistry.Entry> entries, String tag) {
        if (entries == null) {
            return;
        }
        for (WebRegistry.Entry entry : entries) {
            tag(entry, tag);
        }
    }

    static void tag(WebRegistry.Entry entry, String tag) {
        if (entry != null && entry.tags != null && !entry.tags.contains(tag)) {
            entry.tags.add(tag);
        }
    }
}