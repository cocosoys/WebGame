package com.github.cocosoys.mc.webgame.cloud;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * ERP 列表拖拽排序的共用逻辑（云游戏客户端与 Eagler 客户端版本两个服务各有一份同构实现）。
 *
 * <p>顺序规则：提交列表里按顺序分配 0..n-1（未知 id / 重复 id 跳过），未出现在提交列表里的条目
 * 按「当前已排序列表」顺序追加到后面，避免序号冲突。</p>
 */
public final class Ordering {

    private Ordering() {
    }

    /** 可排序条目的最小契约（{@code CloudClient} / {@code ClientVersion} 都满足）。 */
    public interface Orderable {
        String getId();

        int getOrder();

        void setOrder(int order);
    }

    /**
     * 按提交的 id 列表重排：先给命中条目按提交顺序编号，再把未提交的条目接在后面。
     *
     * @param ids      ERP 提交的顺序（可含 null / 未知 id / 重复 id，都会跳过）
     * @param byId     id → 条目
     * @param sorted   当前已按 order 排好序的全部条目（用于追加未提交项）
     */
    public static <T extends Orderable> void applyReorder(List<String> ids,
                                                           Map<String, T> byId,
                                                           List<T> sorted) {
        List<String> applied = new java.util.ArrayList<>();
        int next = 0;
        for (String id : ids) {
            T item = id == null || byId == null ? null : byId.get(id);
            if (item == null || applied.contains(id)) {
                continue;
            }
            item.setOrder(next++);
            applied.add(id);
        }
        for (T item : sorted) {
            if (!applied.contains(item.getId())) {
                item.setOrder(next++);
            }
        }
    }

    /** 当前最大 order；没有条目返回 -1（新增条目取 maxOrder()+1）。 */
    public static int maxOrder(Collection<? extends Orderable> items) {
        int max = -1;
        for (Orderable item : items) {
            if (item.getOrder() > max) {
                max = item.getOrder();
            }
        }
        return max;
    }
}