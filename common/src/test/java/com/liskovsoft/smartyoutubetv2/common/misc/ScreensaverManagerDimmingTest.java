package com.liskovsoft.smartyoutubetv2.common.misc;

import android.app.Activity;
import android.view.View;

import com.liskovsoft.smartyoutubetv2.common.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class ScreensaverManagerDimmingTest {

    @Test
    public void doScreenOff_disable_doScreenOff_roundTripsDimContainerVisibility() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().get();
        ScreensaverManager manager = new ScreensaverManager(activity);

        View dimContainer = activity.getWindow().getDecorView().getRootView().findViewById(R.id.dim_container);
        assertNotNull("dim_container must be attached to root view", dimContainer);

        manager.doScreenOff();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.VISIBLE, dimContainer.getVisibility());
        assertTrue(manager.isScreenOff());

        manager.disable();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.GONE, dimContainer.getVisibility());
        assertFalse(manager.isScreenOff());

        manager.doScreenOff();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.VISIBLE, dimContainer.getVisibility());
        assertTrue(manager.isScreenOff());

        // Also verify disable() undims MODE_SCREEN_OFF even when mIsBlocked is true
        manager.setBlocked(true);
        manager.doScreenOff();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.VISIBLE, dimContainer.getVisibility());

        manager.disable();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.GONE, dimContainer.getVisibility());
        assertFalse(manager.isScreenOff());

        manager.suspend();
    }

    @Test
    public void enableAndResumePreserveScreenOffWhenBlocked_suspendHidesDimOverlay() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().start().resume().get();
        ScreensaverManager manager = new ScreensaverManager(activity);
        View dimContainer = activity.getWindow().getDecorView().getRootView().findViewById(R.id.dim_container);

        manager.setBlocked(true);
        manager.doScreenOff();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.VISIBLE, dimContainer.getVisibility());
        assertTrue(manager.isScreenOff());

        // enable() must not undim when mIsBlocked is true even in MODE_SCREEN_OFF
        manager.enable();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.VISIBLE, dimContainer.getVisibility());
        assertTrue(manager.isScreenOff());

        // suspend() must hide dimContainer even when mIsBlocked is true; resume() restores it
        manager.suspend();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.GONE, dimContainer.getVisibility());

        manager.resume();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(View.VISIBLE, dimContainer.getVisibility());
        assertTrue(manager.isScreenOff());

        manager.suspend();
    }
}
