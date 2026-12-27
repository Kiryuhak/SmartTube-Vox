package com.liskovsoft.smartyoutubetv2.common.exoplayer.errors;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.source.sabr.parser.exceptions.SabrPropagationError;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.mylogger.Log;

import java.io.IOException;

public class SabrDefaultLoadErrorHandlingPolicy extends DashDefaultLoadErrorHandlingPolicy {
    private static final String TAG = SabrDefaultLoadErrorHandlingPolicy.class.getSimpleName();

    public SabrDefaultLoadErrorHandlingPolicy() {
        super();
    }

    public SabrDefaultLoadErrorHandlingPolicy(Clock clock) {
        super(clock);
    }

    @Override
    public long getBlacklistDurationMsFor(int dataType, long loadDurationMs, IOException exception, int errorCount) {
        return super.getBlacklistDurationMsFor(dataType, loadDurationMs, exception, errorCount);
    }
    
    @Override
    public long getRetryDelayMsFor(int dataType, long loadDurationMs, IOException exception, int errorCount) {
        SabrPropagationError propagationError = findCause(exception, SabrPropagationError.class);
        if (propagationError != null) {
            Log.e(TAG, "%s, errorCount: %s", propagationError.getClass().getSimpleName(), errorCount);
            return C.TIME_UNSET; // fatal, no retry. Propagate to ErrorFixerController
        }

        long baseDelayMs = super.getRetryDelayMsFor(dataType, loadDurationMs, exception, errorCount);
        if (baseDelayMs == C.TIME_UNSET) {
            return C.TIME_UNSET;
        }

        if (exception != null && Helpers.contains(exception.getMessage(), "Wait 5 sec")) {
            return Math.max(baseDelayMs, 5_000L);
        }

        return baseDelayMs;
    }
}
