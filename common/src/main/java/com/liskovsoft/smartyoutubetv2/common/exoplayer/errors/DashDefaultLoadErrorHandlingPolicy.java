package com.liskovsoft.smartyoutubetv2.common.exoplayer.errors;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ParserException;
import com.google.android.exoplayer2.upstream.DefaultLoadErrorHandlingPolicy;
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException;
import com.google.android.exoplayer2.upstream.Loader.UnexpectedLoaderException;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Политика обработки сетевых ошибок DASH / Live потоков.
 *
 * VOX 8 Patch #4 + vNext.121:
 * 1. Не блокирует видеодорожку (Track Blacklist) при 404 на краю прямого эфира (transient live-edge 404);
 * 2. Обеспечивает плавный backoff при HTTP 429/503 с учётом RFC 9110 Retry-After (delta-seconds и UTC HTTP-date);
 * 3. Ограничивает повторы при серверных сбоях 5xx;
 * 4. Немедленно останавливает повторы при 401/403 (ACCESS_DENIED), невалидном протоколе и Retry-After > 30s;
 * 5. Предотвращает бесконечные циклы повторов (Bounded Retry).
 */
public class DashDefaultLoadErrorHandlingPolicy extends DefaultLoadErrorHandlingPolicy {
    public interface Clock {
        long currentTimeMillis();
    }

    public static final int MAX_LIVE_SEGMENT_RETRIES = 3;
    public static final int MAX_SERVER_ERROR_RETRIES = 3;
    public static final int MAX_RATE_LIMIT_RETRIES = 4;
    public static final int MAX_GENERIC_RETRIES = 5;
    public static final long MAX_RETRY_AFTER_MS = 30_000L;

    private static final String[] HTTP_DATE_PATTERNS = {
            "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
            "EEEE, dd-MMM-yy HH:mm:ss 'GMT'",
            "EEE MMM d HH:mm:ss yyyy"
    };

    private final Clock clock;

    public DashDefaultLoadErrorHandlingPolicy() {
        this(System::currentTimeMillis);
    }

    public DashDefaultLoadErrorHandlingPolicy(Clock clock) {
        this.clock = clock != null ? clock : System::currentTimeMillis;
    }

    protected static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        Throwable curr = error;
        for (int depth = 0; curr != null && depth < 16; depth++) {
            if (type.isInstance(curr)) {
                return type.cast(curr);
            }
            Throwable next = curr.getCause();
            if (next == curr) {
                break;
            }
            curr = next;
        }
        return null;
    }

    private static boolean isAllDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static long parseHttpDateUtcMs(String value) {
        TimeZone gmt = TimeZone.getTimeZone("GMT");
        for (String pattern : HTTP_DATE_PATTERNS) {
            SimpleDateFormat fmt = new SimpleDateFormat(pattern, Locale.US);
            fmt.setTimeZone(gmt);
            fmt.setLenient(false);
            ParsePosition pos = new ParsePosition(0);
            Date parsed = fmt.parse(value, pos);
            if (parsed != null && pos.getIndex() == value.length()) {
                return parsed.getTime();
            }
        }
        return -1L;
    }

    protected static long parseRetryAfterMs(InvalidResponseCodeException exception, Clock clock) {
        Map<String, List<String>> headers = exception.headerFields;
        if (headers == null || headers.isEmpty()) {
            return -1L;
        }
        long maxValidMs = -1L;
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() == null || !"retry-after".equalsIgnoreCase(entry.getKey())) {
                continue;
            }
            List<String> values = entry.getValue();
            if (values == null) {
                continue;
            }
            for (String raw : values) {
                if (raw == null) {
                    continue;
                }
                String trimmed = raw.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (isAllDigits(trimmed)) {
                    try {
                        long seconds = Long.parseLong(trimmed);
                        if (seconds > MAX_RETRY_AFTER_MS / 1000L) {
                            return Long.MAX_VALUE;
                        }
                        maxValidMs = Math.max(maxValidMs, seconds * 1000L);
                    } catch (NumberFormatException overflow) {
                        // Huge positive all-digit value outside Long.MAX_VALUE is over-budget terminal
                        return Long.MAX_VALUE;
                    }
                } else {
                    long dateMs = parseHttpDateUtcMs(trimmed);
                    if (dateMs >= 0L) {
                        long nowMs = clock.currentTimeMillis();
                        long deltaMs = dateMs > nowMs ? (dateMs - nowMs) : 0L;
                        if (deltaMs > MAX_RETRY_AFTER_MS) {
                            return Long.MAX_VALUE;
                        }
                        maxValidMs = Math.max(maxValidMs, deltaMs);
                    }
                }
            }
        }
        return maxValidMs;
    }

    @Override
    public long getBlacklistDurationMsFor(int dataType, long loadDurationMs, IOException exception, int errorCount) {
        InvalidResponseCodeException httpException = findCause(exception, InvalidResponseCodeException.class);
        if (httpException != null) {
            int responseCode = httpException.responseCode;

            // VOX: Для медиа-сегментов прямого эфира 404 на краю трансляции часто является временной задержкой публикации CDN.
            // Первые MAX_LIVE_SEGMENT_RETRIES попыток НЕ исключают дорожку, позволяя дождаться готовности чанка.
            if (responseCode == 404 && (dataType == C.DATA_TYPE_MEDIA || dataType == C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE)) {
                if (errorCount <= MAX_LIVE_SEGMENT_RETRIES) {
                    return C.TIME_UNSET;
                }
            }

            // HTTP 401/403/429: не блокируем конкретную дорожку, решение принимает retry policy
            if (responseCode == 401 || responseCode == 403 || responseCode == 429) {
                return C.TIME_UNSET;
            }

            // HTTP 5xx: Временный серверный сбой CDN, исключать трек не имеет смысла
            if (responseCode >= 500 && responseCode <= 599) {
                return C.TIME_UNSET;
            }

            return responseCode == 404 || responseCode == 410
                    ? DEFAULT_TRACK_BLACKLIST_MS
                    : C.TIME_UNSET;
        }
        return C.TIME_UNSET;
    }

    @Override
    public long getRetryDelayMsFor(int dataType, long loadDurationMs, IOException exception, int errorCount) {
        if (findCause(exception, ParserException.class) != null
                || findCause(exception, FileNotFoundException.class) != null
                || findCause(exception, UnexpectedLoaderException.class) != null) {
            return C.TIME_UNSET;
        }

        InvalidResponseCodeException httpException = findCause(exception, InvalidResponseCodeException.class);
        if (httpException != null) {
            int responseCode = httpException.responseCode;

            // 401 / 403 (ACCESS_DENIED): не повторять на уровне загрузчика
            if (responseCode == 401 || responseCode == 403) {
                return C.TIME_UNSET;
            }

            // 429: Экспоненциальная задержка или Retry-After (максимум из них в пределах 30s)
            if (responseCode == 429) {
                if (errorCount > MAX_RATE_LIMIT_RETRIES) {
                    return C.TIME_UNSET;
                }
                long retryAfterMs = parseRetryAfterMs(httpException, clock);
                if (retryAfterMs > MAX_RETRY_AFTER_MS) {
                    return C.TIME_UNSET;
                }
                long baseDelayMs = Math.min(1000L * (1L << (errorCount - 1)), 8_000L);
                return retryAfterMs > 0L ? Math.max(baseDelayMs, retryAfterMs) : baseDelayMs;
            }

            // 404 на медиа-сегменте края эфира: короткий контролируемый retry (500мс, 1000мс, 1500мс)
            if (responseCode == 404 && (dataType == C.DATA_TYPE_MEDIA || dataType == C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE)) {
                if (errorCount > MAX_LIVE_SEGMENT_RETRIES) {
                    return C.TIME_UNSET;
                }
                return Math.min(errorCount * 500L, 2_000L);
            }

            // 5xx: Серверные ошибки узлов CDN - ограниченные повторы (503 учитывает Retry-After)
            if (responseCode >= 500 && responseCode <= 599) {
                if (errorCount > MAX_SERVER_ERROR_RETRIES) {
                    return C.TIME_UNSET;
                }
                long baseDelayMs = Math.min(errorCount * 1000L, 3_000L);
                if (responseCode == 503) {
                    long retryAfterMs = parseRetryAfterMs(httpException, clock);
                    if (retryAfterMs > MAX_RETRY_AFTER_MS) {
                        return C.TIME_UNSET;
                    }
                    if (retryAfterMs > 0L) {
                        return Math.max(baseDelayMs, retryAfterMs);
                    }
                }
                return baseDelayMs;
            }
        }

        // Общее ограничение повторов для предотвращения зацикливания
        if (errorCount > MAX_GENERIC_RETRIES) {
            return C.TIME_UNSET;
        }

        return Math.min((errorCount - 1) * 1000L, 5000L);
    }
}
