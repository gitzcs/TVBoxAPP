package com.github.tvbox.osc.util.live;

import com.github.tvbox.osc.bean.LiveChannelGroup;

import java.util.List;

/** 上下换台：单分组也能循环，跨组跳过空分组和加密分组。 */
public final class LiveChannelNavigator {
    private LiveChannelNavigator() { }

    public static Integer[] next(List<LiveChannelGroup> groups, int groupIndex,
                                 int channelIndex, int direction, boolean crossGroup) {
        if (groupIndex < 0 || groupIndex >= groups.size()) return new Integer[]{-1, -1};
        int count = groups.get(groupIndex).getLiveChannels().size();
        int step = direction > 0 ? 1 : -1;
        int next = channelIndex + step;
        if (next >= 0 && next < count) return new Integer[]{groupIndex, next};
        if (crossGroup) {
            // 有界遍历，只有一个收藏分组或其他分组均加密时也不会死循环。
            for (int offset = 1; offset < groups.size(); offset++) {
                int candidate = (groupIndex + step * offset + groups.size()) % groups.size();
                LiveChannelGroup group = groups.get(candidate);
                if (group.getGroupPassword().isEmpty() && !group.getLiveChannels().isEmpty()) {
                    return new Integer[]{candidate, step > 0 ? 0 : group.getLiveChannels().size() - 1};
                }
            }
        }
        return count == 0 ? new Integer[]{-1, -1}
                : new Integer[]{groupIndex, step > 0 ? 0 : count - 1};
    }
}
