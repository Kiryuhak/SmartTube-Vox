package com.liskovsoft.smartyoutubetv2.tv.vot;

import android.app.Activity;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.TopRightTimeMode;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.time.DateTimeView;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.time.EndingTimeView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class VoxF293DebugInfoCardTest {

    private Activity activity;
    private LinearLayout wrapper;
    private DateTimeView globalTime;
    private EndingTimeView globalEndingTime;

    @Before
    public void setUp() {
        activity = Robolectric.buildActivity(Activity.class).create().start().resume().get();
        FrameLayout root = new FrameLayout(activity);
        wrapper = new LinearLayout(activity);
        wrapper.setId(R.id.player_overlay_wrapper);
        globalTime = new DateTimeView(activity);
        globalTime.setId(R.id.global_time);
        globalEndingTime = new EndingTimeView(activity);
        globalEndingTime.setId(R.id.global_ending_time);
        wrapper.addView(globalTime);
        wrapper.addView(globalEndingTime);
        root.addView(wrapper);
        activity.setContentView(root);

        VoxDebugInfoCardController.setEnabled(false);
        VoxDebugInfoCardController.setDurationMs(5_000L);
    }

    @After
    public void tearDown() {
        VoxDebugInfoCardController.detach(activity);
        VoxDebugInfoCardController.setEnabled(false);
    }

    @Test
    public void testDefaultOffDoesNotShowCardOrSuppressClock() {
        PlayerData pd = PlayerData.instance(activity);
        pd.setTopRightTimeMode(TopRightTimeMode.CURRENT_TIME_AND_REMAINING_TIME);
        globalTime.setVisibility(View.VISIBLE);
        globalEndingTime.setVisibility(View.VISIBLE);

        VoxDebugInfoCardController.Instance inst = VoxDebugInfoCardController.getOrAttach(activity);
        inst.showSyntheticDemoCard(false);

        assertFalse("Default OFF must not display synthetic card", inst.isVisible());
        assertFalse(inst.isClockSuppressed());
        assertEquals(View.VISIBLE, globalTime.getVisibility());
        assertEquals(View.VISIBLE, globalEndingTime.getVisibility());
    }

    @Test
    public void testShowSuppressesOnlyClocksAndTimeoutRestoresLiveMode() {
        PlayerData pd = PlayerData.instance(activity);
        pd.setTopRightTimeMode(TopRightTimeMode.CURRENT_TIME_AND_REMAINING_TIME);
        globalTime.setVisibility(View.VISIBLE);
        globalEndingTime.setVisibility(View.VISIBLE);

        VoxDebugInfoCardController.setEnabled(true);
        VoxDebugInfoCardController.Instance inst = VoxDebugInfoCardController.getOrAttach(activity);
        inst.showSyntheticDemoCard(false);

        assertTrue(inst.isVisible());
        assertTrue(inst.isClockSuppressed());
        assertFalse("Appearing teaser must not steal focus", inst.isCardFocused());
        assertEquals(View.GONE, globalTime.getVisibility());
        assertEquals(View.GONE, globalEndingTime.getVisibility());

        // Change user clock mode while card is visible -> restore must use NEW live mode (NONE)
        pd.setTopRightTimeMode(TopRightTimeMode.OFF);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(5_100L, TimeUnit.MILLISECONDS);

        assertFalse(inst.isVisible());
        assertFalse(inst.isClockSuppressed());
        assertEquals("Disabled clock must stay GONE after restore", View.GONE, globalTime.getVisibility());
        assertEquals(View.GONE, globalEndingTime.getVisibility());
    }

    @Test
    public void testRapidOffRestoresClockImmediately() {
        PlayerData pd = PlayerData.instance(activity);
        pd.setTopRightTimeMode(TopRightTimeMode.CURRENT_TIME_ONLY);
        globalTime.setVisibility(View.VISIBLE);
        globalEndingTime.setVisibility(View.GONE);

        VoxDebugInfoCardController.setEnabled(true);
        VoxDebugInfoCardController.Instance inst = VoxDebugInfoCardController.getOrAttach(activity);
        inst.showSyntheticDemoCard(false);
        assertEquals(View.GONE, globalTime.getVisibility());

        VoxDebugInfoCardController.setEnabled(false);
        assertFalse(inst.isVisible());
        assertFalse(inst.isClockSuppressed());
        assertEquals(View.VISIBLE, globalTime.getVisibility());
        assertEquals(View.GONE, globalEndingTime.getVisibility());
    }
}
