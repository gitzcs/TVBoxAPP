package com.github.tvbox.osc.util;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 低端设备识别的纯函数测试。
 */
public class DevicePerfTest {

    @Test
    public void detectsLowRamAndSmallHeapAndOldAndroidAndDualCore() {
        assertTrue(DevicePerf.isLowEnd(true, 512L * 1024 * 1024, 30, 8, "arm64-v8a"));
        assertTrue(DevicePerf.isLowEnd(false, 128L * 1024 * 1024, 28, 4, "arm64-v8a"));
        assertTrue(DevicePerf.isLowEnd(false, 512L * 1024 * 1024, 22, 4, "armeabi-v7a"));
        assertTrue(DevicePerf.isLowEnd(false, 512L * 1024 * 1024, 25, 2, "arm64-v8a"));
        assertTrue(DevicePerf.isLowEnd(false, 256L * 1024 * 1024, 25, 4, "armeabi-v7a"));
    }

    @Test
    public void treatsModernHighRamMultiCoreDeviceAsNormal() {
        assertFalse(DevicePerf.isLowEnd(false, 512L * 1024 * 1024, 25, 4, "x86"));
        assertFalse(DevicePerf.isLowEnd(false, 512L * 1024 * 1024, 33, 8, "arm64-v8a"));
    }
}
