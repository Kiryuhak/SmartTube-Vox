/*
 * Copyright (C) 2026 Dual VoT contributors
 *
 * Licensed under the GNU General Public License v3.0.
 */

package com.liskovsoft.smartyoutubetv2.common.vot.yandex;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.liskovsoft.sharedutils.mylogger.Log;

/**
 * Safe logger for Yandex VOT backend and state machine that delegates to SmartTube logger
 * and remains testable in local JVM unit tests without Android runtime mocks.
 */
public final class YandexVotLog {
    @VisibleForTesting
    public interface TestSink {
        void onLog(@NonNull String level, @Nullable String tag, @Nullable String msg);
    }

    @Nullable
    private static volatile TestSink testSink;

    private YandexVotLog() {
    }

    @VisibleForTesting
    public static void setTestSink(@Nullable TestSink sink) {
        testSink = sink;
    }

    @VisibleForTesting
    public static void clearTestSink() {
        testSink = null;
    }

    private static void notifySink(@NonNull String level, @Nullable String tag, @Nullable String msg) {
        TestSink sink = testSink;
        if (sink != null) {
            sink.onLog(level, tag, msg);
        }
    }

    public static void d(String tag, String msg) {
        notifySink("D", tag, msg);
        try {
            Log.d(tag, msg);
        } catch (Throwable ignored) {
            // Android mock fallback in JVM unit tests
        }
    }

    public static void i(String tag, String msg) {
        notifySink("I", tag, msg);
        try {
            Log.i(tag, msg);
        } catch (Throwable ignored) {
            // Android mock fallback in JVM unit tests
        }
    }

    public static void w(String tag, String msg) {
        notifySink("W", tag, msg);
        try {
            Log.w(tag, msg);
        } catch (Throwable ignored) {
            // Android mock fallback in JVM unit tests
        }
    }

    public static void e(String tag, String msg) {
        notifySink("E", tag, msg);
        try {
            Log.e(tag, msg);
        } catch (Throwable ignored) {
            // Android mock fallback in JVM unit tests
        }
    }
}
