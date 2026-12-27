package com.liskovsoft.smartyoutubetv2.tv.vot;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.TopRightTimeMode;
import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.ui.widgets.time.EndingTimeView;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Debug-only synthetic Info Card overlay prototype (DEBUG_SYNTHETIC_INFO_CARDS_DEMO).
 *
 * Production YouTube Info Cards metadata is BLOCKED_METADATA in MediaServiceCore.
 * This controller lives exclusively in `src/debug/`, places a compact card in the top-right
 * `player_overlay_wrapper` zone, temporarily suppresses ONLY `global_time` and `global_ending_time`
 * via a suppression token, and restores live `PlayerData.getTopRightTimeMode()` visibility
 * on timeout, dismiss, OFF toggle, or teardown.
 */
public final class VoxDebugInfoCardController {
    private static final String TAG = "VoxDebugInfoCard";
    public static final long DEFAULT_DURATION_MS = 5_000L;

    private static volatile boolean sEnabled = false;
    private static volatile long sDurationMs = DEFAULT_DURATION_MS;
    private static final Map<Activity, Instance> sInstances = new WeakHashMap<>();

    private VoxDebugInfoCardController() {
    }

    public static void setEnabled(boolean enabled) {
        sEnabled = enabled;
        if (!enabled) {
            for (Instance inst : sInstances.values()) {
                if (inst != null) {
                    inst.dismissAndRestoreClocks();
                }
            }
        }
    }

    public static boolean isEnabled() {
        return sEnabled;
    }

    public static void setDurationMs(long durationMs) {
        if (durationMs >= 1_000L && durationMs <= 15_000L) {
            sDurationMs = durationMs;
        }
    }

    public static Instance getOrAttach(Activity activity) {
        if (!BuildConfig.DEBUG || activity == null) {
            return null;
        }
        Instance existing = sInstances.get(activity);
        if (existing != null) {
            return existing;
        }
        Instance created = new Instance(activity);
        sInstances.put(activity, created);
        return created;
    }

    public static void detach(Activity activity) {
        if (activity == null) {
            return;
        }
        Instance inst = sInstances.remove(activity);
        if (inst != null) {
            inst.dismissAndRestoreClocks();
        }
    }

    public static final class Instance {
        private final WeakReference<Activity> mActivityRef;
        private final Handler mHandler = new Handler(Looper.getMainLooper());
        private LinearLayout mCardView;
        private Button mOpenBtn;
        private Button mHideBtn;
        private WeakReference<View> mPreviousFocusRef;
        private boolean mClockSuppressionTokenActive = false;
        private int mSessionGeneration = 0;

        private final Runnable mTimeoutRunnable = () -> {
            if (isCardFocused()) {
                // Bounded interactive state: do not yank focus out from under DPAD.
                scheduleTimeout(mSessionGeneration);
                return;
            }
            dismissAndRestoreClocks();
        };

        Instance(Activity activity) {
            mActivityRef = new WeakReference<>(activity);
        }

        public boolean isVisible() {
            return mCardView != null && mCardView.getVisibility() == View.VISIBLE;
        }

        public boolean isClockSuppressed() {
            return mClockSuppressionTokenActive;
        }

        public void showSyntheticDemoCard(boolean stealFocus) {
            if (!BuildConfig.DEBUG || !sEnabled) {
                return;
            }
            Activity activity = mActivityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            ViewGroup wrapper = activity.findViewById(R.id.player_overlay_wrapper);
            if (wrapper == null) {
                return;
            }

            ensureCardView(activity, wrapper);
            acquireClockSuppression(activity);

            mSessionGeneration++;
            mCardView.setVisibility(View.VISIBLE);
            if (stealFocus && mOpenBtn != null) {
                View currentFocus = activity.getCurrentFocus();
                if (currentFocus != null && currentFocus != mOpenBtn && currentFocus != mHideBtn) {
                    mPreviousFocusRef = new WeakReference<>(currentFocus);
                }
                mOpenBtn.requestFocus();
            }
            scheduleTimeout(mSessionGeneration);
            Log.i(TAG, "DEBUG_SYNTHETIC_INFO_CARDS_DEMO: shown (gen=" + mSessionGeneration + ")");
        }

        public void focusCard() {
            Activity activity = mActivityRef.get();
            if (activity == null || !isVisible() || mOpenBtn == null) {
                return;
            }
            View currentFocus = activity.getCurrentFocus();
            if (currentFocus != null && currentFocus != mOpenBtn && currentFocus != mHideBtn) {
                mPreviousFocusRef = new WeakReference<>(currentFocus);
            }
            mOpenBtn.requestFocus();
        }

        public void dismissAndRestoreClocks() {
            mHandler.removeCallbacks(mTimeoutRunnable);
            mSessionGeneration++;
            boolean wasFocused = isCardFocused();
            if (mCardView != null) {
                mCardView.setVisibility(View.GONE);
            }
            Activity activity = mActivityRef.get();
            if (activity != null) {
                releaseClockSuppression(activity);
                if (wasFocused && mPreviousFocusRef != null) {
                    View prev = mPreviousFocusRef.get();
                    if (prev != null && prev.isFocusable()) {
                        prev.requestFocus();
                    }
                }
            }
            mPreviousFocusRef = null;
        }

        public boolean isCardFocused() {
            return mCardView != null && (mCardView.hasFocus()
                    || (mOpenBtn != null && mOpenBtn.isFocused())
                    || (mHideBtn != null && mHideBtn.isFocused()));
        }

        private void scheduleTimeout(int generation) {
            mHandler.removeCallbacks(mTimeoutRunnable);
            if (generation == mSessionGeneration) {
                mHandler.postDelayed(mTimeoutRunnable, sDurationMs);
            }
        }

        private void acquireClockSuppression(Activity activity) {
            mClockSuppressionTokenActive = true;
            View clock = activity.findViewById(R.id.global_time);
            View ending = activity.findViewById(R.id.global_ending_time);
            if (clock != null) {
                clock.setVisibility(View.GONE);
            }
            if (ending != null) {
                ending.setVisibility(View.GONE);
            }
        }

        private void releaseClockSuppression(Activity activity) {
            if (!mClockSuppressionTokenActive) {
                return;
            }
            mClockSuppressionTokenActive = false;
            TopRightTimeMode mode = PlayerData.instance(activity).getTopRightTimeMode();
            View clock = activity.findViewById(R.id.global_time);
            View ending = activity.findViewById(R.id.global_ending_time);
            if (clock != null) {
                clock.setVisibility(mode.showClock ? View.VISIBLE : View.GONE);
            }
            if (ending != null) {
                ending.setVisibility(mode.showSecondTime ? View.VISIBLE : View.GONE);
                if (ending instanceof EndingTimeView && mode.showSecondTime) {
                    ((EndingTimeView) ending).update();
                }
            }
        }

        private void ensureCardView(Activity activity, ViewGroup wrapper) {
            if (mCardView != null) {
                return;
            }
            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(activity, 12);
            card.setPadding(pad, pad, pad, pad);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.argb(220, 18, 26, 40));
            bg.setCornerRadius(dp(activity, 10));
            bg.setStroke(dp(activity, 2), Color.rgb(30, 136, 229));
            card.setBackground(bg);

            TextView badge = new TextView(activity);
            badge.setText("ℹ Подсказка автора (DEBUG DEMO)");
            badge.setTextColor(Color.rgb(100, 181, 246));
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);

            TextView title = new TextView(activity);
            title.setText("DEBUG_SYNTHETIC_INFO_CARDS_DEMO\nОффлайн-демо правой карточки");
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            title.setPadding(0, dp(activity, 4), 0, dp(activity, 8));

            LinearLayout btnRow = new LinearLayout(activity);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);

            Button openBtn = new Button(activity);
            openBtn.setText("Открыть");
            openBtn.setFocusable(true);
            openBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            openBtn.setOnClickListener(v -> {
                // Safe offline fixture dispatch only (no network navigation)
                java.io.File verified = YandexVotTestReceiver.prepareVerifiedOfflineQaFixture(activity);
                if (verified != null) {
                    VoxTestIntentHooks.setPendingOfflineQaFixture(verified);
                    VoxTestIntentHooks.handlePlaybackTestIntent(activity, null);
                }
                dismissAndRestoreClocks();
            });

            Button hideBtn = new Button(activity);
            hideBtn.setText("Скрыть");
            hideBtn.setFocusable(true);
            hideBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            hideBtn.setOnClickListener(v -> dismissAndRestoreClocks());

            View.OnKeyListener backListener = (v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    dismissAndRestoreClocks();
                    return true;
                }
                return false;
            };
            openBtn.setOnKeyListener(backListener);
            hideBtn.setOnKeyListener(backListener);

            btnRow.addView(openBtn);
            btnRow.addView(hideBtn);

            card.addView(badge);
            card.addView(title);
            card.addView(btnRow);
            card.setVisibility(View.GONE);

            wrapper.addView(card);
            mCardView = card;
            mOpenBtn = openBtn;
            mHideBtn = hideBtn;
        }

        private static int dp(Context c, int dp) {
            return Math.round(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, dp, c.getResources().getDisplayMetrics()));
        }
    }
}
