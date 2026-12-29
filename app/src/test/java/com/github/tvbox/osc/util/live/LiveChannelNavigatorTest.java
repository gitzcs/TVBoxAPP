package com.github.tvbox.osc.util.live;

import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.bean.LiveChannelItem;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import static org.junit.Assert.assertArrayEquals;

public class LiveChannelNavigatorTest {
    private LiveChannelGroup group(int count, String password) {
        LiveChannelGroup group = new LiveChannelGroup();
        group.setGroupPassword(password);
        ArrayList<LiveChannelItem> channels = new ArrayList<>();
        for (int i = 0; i < count; i++) channels.add(new LiveChannelItem());
        group.setLiveChannels(channels);
        return group;
    }

    @Test(timeout = 1000) public void oneFavoriteGroupWrapsWithCrossGroupEnabled() {
        assertArrayEquals(new Integer[]{0, 0}, LiveChannelNavigator.next(
                Arrays.asList(group(2, "")), 0, 1, 1, true));
        assertArrayEquals(new Integer[]{0, 1}, LiveChannelNavigator.next(
                Arrays.asList(group(2, "")), 0, 0, -1, true));
    }

    @Test(timeout = 1000) public void otherLockedOrEmptyGroupsCannotTrapChannelSwitching() {
        assertArrayEquals(new Integer[]{0, 0}, LiveChannelNavigator.next(
                Arrays.asList(group(1, ""), group(2, "1234"), group(0, "")), 0, 0, 1, true));
    }

    @Test public void skipsLockedAndEmptyGroupsInBothDirections() {
        java.util.List<LiveChannelGroup> groups = Arrays.asList(
                group(1, ""), group(2, "1234"), group(0, ""), group(3, ""));
        assertArrayEquals(new Integer[]{3, 0}, LiveChannelNavigator.next(groups, 0, 0, 1, true));
        assertArrayEquals(new Integer[]{3, 2}, LiveChannelNavigator.next(groups, 0, 0, -1, true));
        assertArrayEquals(new Integer[]{0, 0}, LiveChannelNavigator.next(groups, 0, 0, 1, false));
    }
}
