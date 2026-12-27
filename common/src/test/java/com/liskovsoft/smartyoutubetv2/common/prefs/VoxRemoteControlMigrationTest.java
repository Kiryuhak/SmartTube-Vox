package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.content.Context;
import com.liskovsoft.sharedutils.helpers.FileHelpers;
import com.liskovsoft.sharedutils.helpers.Helpers;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class VoxRemoteControlMigrationTest {

    private Context mContext;

    private static void resetRemoteControlSingleton() throws Exception {
        Field f = RemoteControlData.class.getDeclaredField("sInstance");
        f.setAccessible(true);
        f.set(null, null);
    }

    @Before
    public void setUp() throws Exception {
        mContext = RuntimeEnvironment.getApplication();
        resetRemoteControlSingleton();
        AppPrefs.instance(mContext).clear();
        AppPrefs.unhold();
        FileHelpers.delete(new File(FileHelpers.getFilesDir(mContext), "app_prefs"));
    }

    @After
    public void tearDown() throws Exception {
        resetRemoteControlSingleton();
        AppPrefs.instance(mContext).clear();
        AppPrefs.unhold();
        FileHelpers.delete(new File(FileHelpers.getFilesDir(mContext), "app_prefs"));
    }

    @Test
    public void legacyNineFieldFormat_preservesExternalLaunchAndClearsDial() {
        String legacy9 = Helpers.mergeData(null, null, true, false, true, false, null, true, true);
        AppPrefs.instance(mContext).setData("device_link_data", legacy9);

        RemoteControlData data = RemoteControlData.instance(mContext);
        assertTrue("split[8] in 9-field format must migrate to externalLaunchEnabled", data.isExternalLaunchEnabled());
        assertFalse("mIsDialEnabled must default to false when migrating 9-field format", data.isDialEnabled());
    }

    @Test
    public void modernElevenFieldFormat_preservesDialUdnAndExternalLaunch() {
        String modern11 = Helpers.mergeData(null, null, true, false, true, false, null, true, true, "uuid:dial-123", false);
        AppPrefs.instance(mContext).setData("device_link_data", modern11);

        RemoteControlData data = RemoteControlData.instance(mContext);
        assertTrue(data.isDialEnabled());
        assertEquals("uuid:dial-123", data.getDialUdn());
        assertFalse(data.isExternalLaunchEnabled());
    }

    @Test
    public void nullOrEmptyAndEightFieldFormat_defaultSafely() throws Exception {
        AppPrefs.instance(mContext).setData("device_link_data", null);
        RemoteControlData emptyData = RemoteControlData.instance(mContext);
        assertFalse(emptyData.isDialEnabled());
        assertFalse(emptyData.isExternalLaunchEnabled());

        resetRemoteControlSingleton();
        String legacy8 = Helpers.mergeData(null, null, true, true, false, true, null, true);
        AppPrefs.instance(mContext).setData("device_link_data", legacy8);
        RemoteControlData data8 = RemoteControlData.instance(mContext);
        assertTrue(data8.isDeviceLinkEnabled());
        assertTrue(data8.isFinishOnDisconnectEnabled());
        assertFalse(data8.isDialEnabled());
        assertFalse(data8.isExternalLaunchEnabled());
    }

    @Test
    public void tenFieldFormat_preservesDialAndDefaultsExternalLaunchFalse() {
        String legacy10 = Helpers.mergeData(null, null, true, false, true, false, null, true, true, "uuid:dial-10");
        AppPrefs.instance(mContext).setData("device_link_data", legacy10);

        RemoteControlData data10 = RemoteControlData.instance(mContext);
        assertTrue(data10.isDialEnabled());
        assertEquals("uuid:dial-10", data10.getDialUdn());
        assertFalse(data10.isExternalLaunchEnabled());
    }
}
