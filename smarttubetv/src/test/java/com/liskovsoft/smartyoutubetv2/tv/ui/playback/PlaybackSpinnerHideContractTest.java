package com.liskovsoft.smartyoutubetv2.tv.ui.playback;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

import androidx.leanback.app.ProgressBarManager;

import com.liskovsoft.smartyoutubetv2.common.exoplayer.controller.ExoPlayerController;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.assertEquals;

/**
 * Focused regression tests for PlaybackFragment.showProgressBar(boolean) spinner hiding.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PlaybackSpinnerHideContractTest {

    private static final class StubExoPlayerController extends ExoPlayerController {
        private final boolean loading;
        private final boolean buffering;

        StubExoPlayerController(Context context, boolean loading, boolean buffering) {
            super(context, null);
            this.loading = loading;
            this.buffering = buffering;
        }

        @Override
        public boolean isLoading() {
            return loading;
        }

        @Override
        public boolean isBuffering() {
            return buffering;
        }
    }

    private static ProgressBarManager createProgressBarManager(FrameLayout root) {
        ProgressBarManager pbm = new ProgressBarManager();
        pbm.setRootView(root);
        pbm.setInitialDelay(0);
        return pbm;
    }

    private static PlaybackFragment createFragment(ProgressBarManager pbm, ExoPlayerController controller) {
        PlaybackFragment fragment = new PlaybackFragment() {
            @Override
            public ProgressBarManager getProgressBarManager() {
                return pbm;
            }
        };
        ReflectionHelpers.setField(fragment, "mExoPlayerController", controller);
        return fragment;
    }

    @Test
    public void hideAlwaysHidesEvenWhenBackgroundIsLoadingTrue() {
        Context ctx = RuntimeEnvironment.getApplication();
        FrameLayout root = new FrameLayout(ctx);
        ProgressBarManager pbm = createProgressBarManager(root);
        pbm.show();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(1, root.getChildCount());
        assertEquals(View.VISIBLE, root.getChildAt(0).getVisibility());

        StubExoPlayerController controller = new StubExoPlayerController(ctx, true, false);
        PlaybackFragment fragment = createFragment(pbm, controller);
        fragment.showProgressBar(false);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        assertEquals(0, root.getChildCount());
    }

    @Test
    public void hideAlwaysHidesEvenWhenIsBufferingTrue() {
        Context ctx = RuntimeEnvironment.getApplication();
        FrameLayout root = new FrameLayout(ctx);
        ProgressBarManager pbm = createProgressBarManager(root);
        pbm.show();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(1, root.getChildCount());

        StubExoPlayerController controller = new StubExoPlayerController(ctx, true, true);
        PlaybackFragment fragment = createFragment(pbm, controller);
        fragment.showProgressBar(false);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        assertEquals(0, root.getChildCount());
    }

    @Test
    public void showIsSuppressedWhileAlreadyBuffering() {
        Context ctx = RuntimeEnvironment.getApplication();
        FrameLayout root = new FrameLayout(ctx);
        ProgressBarManager pbm = createProgressBarManager(root);
        StubExoPlayerController controller = new StubExoPlayerController(ctx, false, true);

        PlaybackFragment fragment = createFragment(pbm, controller);
        fragment.showProgressBar(true);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        assertEquals(0, root.getChildCount());
    }

    @Test
    public void showProceedsWhenNotBufferingEvenIfBackgroundLoading() {
        Context ctx = RuntimeEnvironment.getApplication();
        FrameLayout root = new FrameLayout(ctx);
        ProgressBarManager pbm = createProgressBarManager(root);
        StubExoPlayerController controller = new StubExoPlayerController(ctx, true, false);

        PlaybackFragment fragment = createFragment(pbm, controller);
        fragment.showProgressBar(true);
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        assertEquals(1, root.getChildCount());
        assertEquals(View.VISIBLE, root.getChildAt(0).getVisibility());
    }
}
