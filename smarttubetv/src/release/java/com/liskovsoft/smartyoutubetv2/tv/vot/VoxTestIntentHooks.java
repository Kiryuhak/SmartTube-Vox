package com.liskovsoft.smartyoutubetv2.tv.vot;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

/**
 * Release no-op implementation of test intent hooks.
 * Physically excludes all debug/test receivers and actions from release builds.
 */
public final class VoxTestIntentHooks {
    private VoxTestIntentHooks() {
    }

    public static void forwardSplashTestIntent(Context context, Intent intent) {
        // No-op in release builds.
    }

    public static void registerPlaybackTestReceiver(Activity activity) {
        // No-op in release builds.
    }

    public static void unregisterPlaybackTestReceiver(Activity activity) {
        // No-op in release builds.
    }

    public static void handlePlaybackTestIntent(Activity activity, Intent intent) {
        // No-op in release builds.
    }
}
