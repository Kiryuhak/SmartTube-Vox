package com.liskovsoft.smartyoutubetv2.common.prefs;

import android.annotation.SuppressLint;
import android.content.Context;
import android.text.TextUtils;

import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.prefs.SharedPreferencesBase;

public class VotData extends SharedPreferencesBase {
    private static final String PREFS_NAME = "vot_data";
    private static final String OAUTH_TOKEN = "yandex_oauth_token";
    private static final String OAUTH_EXPIRES_AT = "yandex_oauth_expires_at";
    private static final String LIVELY_VOICE = "use_lively_voice";
    private static final String PREF_ONBOARDING_SHOWN = "yandex_onboarding_shown";
    private static final String PREF_PLAYER_HINT_SHOWN = "vot_player_hint_shown";
    private static final String ORIGINAL_VOLUME_PERCENT = "original_volume_percent";
    private static final String TRANSLATION_VOLUME_PERCENT = "translation_volume_percent";
    private static final String AUTO_TRANSLATE = "auto_translate_enabled";
    private static final String AUTO_ACTIVATE_READY_TRANSLATION = "auto_activate_ready_translation";
    private static final String PAUSE_WHILE_PREPARING_TRANSLATION = "pause_while_preparing_translation";
    private static final String TARGET_LANGUAGE = "target_language";
    private static final String SOURCE_LANGUAGE = "source_language";
    private static final String PREFER_YOUTUBE_AUTO_DUB = "prefer_youtube_auto_dub";
    private static final String AUTH_STATE = "yandex_auth_state";
    private static final String VOX_PROXY_ENABLED = "vox_proxy_enabled";
    private static final String VOX_PROXY_TYPE = "vox_proxy_type";
    private static final String VOX_PROXY_HOST = "vox_proxy_host";
    private static final String VOX_PROXY_PORT = "vox_proxy_port";
    private static final String VOX_PROXY_USERNAME = "vox_proxy_username";
    private static final String VOX_PROXY_PASSWORD = "vox_proxy_password";
    private static final String AUTO_VOLUME_ENABLED = "auto_volume_enabled";
    private static final String SMART_DUCKING_ENABLED = "smart_ducking_enabled";
    private static final String SYNC_VOLUME_ENABLED = "sync_volume_enabled";
    private static final String AUDIO_BOOSTER_ENABLED = "audio_booster_enabled";
    private static final String AUDIO_BOOSTER_PERCENT = "audio_booster_percent";
    private static final String AUTO_SUBTITLES_ENABLED = "auto_subtitles_enabled";
    private static final String SUBTITLE_SMART_LAYOUT_ENABLED = "subtitle_smart_layout_enabled";
    private static final String SUBTITLE_HIGHLIGHT_WORDS_ENABLED = "subtitle_highlight_words_enabled";
    private static final String PREFERRED_SUBTITLE_LANGUAGE = "preferred_subtitle_language";
    private static final String DONT_TRANSLATE_LANGUAGES = "dont_translate_languages";
    private static final int DEFAULT_ORIGINAL_VOLUME_PERCENT = 5;
    private static final int DEFAULT_TRANSLATION_VOLUME_PERCENT = 100;

    /**
     * Состояние OAuth-авторизации Яндекс ID.
     *
     * Различает «токен есть» от «токен проверен» — два принципиально разных случая.
     * Переходы:
     *   Установка токена → UNVERIFIED
     *   Успешный перевод (Lively) → CONFIRMED
     *   HTTP 401 бэкенда → REJECTED (токен остаётся в SharedPreferences!)
     *   Явный logout пользователя → сброс токена + ABSENT
     */
    public enum AuthState {
        /** Токен не задан — пользователь не авторизован. */
        ABSENT,
        /**
         * Токен задан, но ещё не проверялся реальным запросом к бэкенду.
         * Устанавливается при setOAuthToken() и сохраняется до первого запроса Lively.
         */
        UNVERIFIED,
        /** Токен успешно использован — бэкенд принял его в текущей сессии. */
        CONFIRMED,
        /**
         * Бэкенд вернул HTTP 401 при запросе с данным токеном.
         * Токен остаётся в SharedPreferences — пользователь может его исправить.
         * Lively Voice выключается до повторного подтверждения.
         */
        REJECTED
    }

    private static final Object PORTABLE_TX_LOCK = new Object();
    private static final Object SNAPSHOT_ABSENT = new Object();

    public interface BatchCommitter {
        boolean commit(android.content.SharedPreferences.Editor editor);
    }

    public static final class PortableApplyOutcome {
        public enum Status {
            COMPLETE,
            NO_MUTATION,
            ROLLED_BACK,
            RECOVERY_REQUIRED
        }

        private final Status mStatus;
        private final int mAppliedCount;
        private final boolean mRollbackAttempted;
        private final boolean mRollbackVerified;
        private final String mErrorCode;

        public PortableApplyOutcome(Status status, int appliedCount, boolean rollbackAttempted,
                                    boolean rollbackVerified, String errorCode) {
            mStatus = status;
            mAppliedCount = appliedCount;
            mRollbackAttempted = rollbackAttempted;
            mRollbackVerified = rollbackVerified;
            mErrorCode = errorCode;
        }

        public Status getStatus() {
            return mStatus;
        }

        public int getAppliedCount() {
            return mAppliedCount;
        }

        public boolean isRollbackAttempted() {
            return mRollbackAttempted;
        }

        public boolean isRollbackVerified() {
            return mRollbackVerified;
        }

        public String getErrorCode() {
            return mErrorCode;
        }

        public boolean isComplete() {
            return mStatus == Status.COMPLETE;
        }

        public boolean isRecoveryRequired() {
            return mStatus == Status.RECOVERY_REQUIRED;
        }
    }

    public static final class PortableSnapshot {
        private final java.util.Map<String, Object> mValues;

        private PortableSnapshot(java.util.Map<String, Object> values) {
            mValues = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(values));
        }

        public java.util.Map<String, String> toNonSecretManifestFlags() {
            java.util.Map<String, String> flags = new java.util.LinkedHashMap<>();
            for (java.util.Map.Entry<String, Object> entry : mValues.entrySet()) {
                flags.put(entry.getKey(), entry.getValue() == SNAPSHOT_ABSENT ? "ABSENT" : "PRESENT");
            }
            return java.util.Collections.unmodifiableMap(flags);
        }

        private static boolean isSensitiveNonPortableKey(String key) {
            if (key == null) {
                return true;
            }
            String lower = key.toLowerCase(java.util.Locale.US);
            return OAUTH_TOKEN.equals(key)
                    || OAUTH_EXPIRES_AT.equals(key)
                    || AUTH_STATE.equals(key)
                    || VOX_PROXY_ENABLED.equals(key)
                    || VOX_PROXY_TYPE.equals(key)
                    || VOX_PROXY_HOST.equals(key)
                    || VOX_PROXY_PORT.equals(key)
                    || VOX_PROXY_USERNAME.equals(key)
                    || VOX_PROXY_PASSWORD.equals(key)
                    || "yandex_refresh_token".equals(key)
                    || "sid".equalsIgnoreCase(key)
                    || lower.contains("token")
                    || lower.contains("password")
                    || lower.contains("secret");
        }

        public org.json.JSONObject toPortableJournalJson() {
            org.json.JSONObject root = new org.json.JSONObject();
            java.util.TreeSet<String> sortedKeys = new java.util.TreeSet<>(PORTABLE_BACKUP_KEYS);
            for (String key : sortedKeys) {
                if (!PORTABLE_BACKUP_KEYS.contains(key) || isSensitiveNonPortableKey(key)) {
                    throw new IllegalStateException("Non-portable or sensitive key rejected: " + key);
                }
                Object val = mValues.get(key);
                try {
                    org.json.JSONObject entry = new org.json.JSONObject();
                    if (val == null || val == SNAPSHOT_ABSENT) {
                        entry.put("present", false);
                    } else if (PORTABLE_STRING_KEYS.contains(key)) {
                        if (!(val instanceof String)) {
                            throw new IllegalStateException("Expected String for " + key);
                        }
                        entry.put("present", true);
                        entry.put("type", "STRING");
                        entry.put("value", (String) val);
                    } else if (PORTABLE_INT_KEYS.contains(key)) {
                        Integer exact = toExactInt(val);
                        if (exact == null) {
                            throw new IllegalStateException("Expected Integer for " + key);
                        }
                        entry.put("present", true);
                        entry.put("type", "INT");
                        entry.put("value", exact);
                    } else if (PORTABLE_BOOLEAN_KEYS.contains(key)) {
                        if (!(val instanceof Boolean)) {
                            throw new IllegalStateException("Expected Boolean for " + key);
                        }
                        entry.put("present", true);
                        entry.put("type", "BOOL");
                        entry.put("value", (Boolean) val);
                    } else {
                        throw new IllegalStateException("Unmapped portable key: " + key);
                    }
                    root.put(key, entry);
                } catch (org.json.JSONException e) {
                    throw new IllegalStateException("Failed serializing portable journal snapshot", e);
                }
            }
            return root;
        }

        public static PortableSnapshot fromPortableJournalJson(org.json.JSONObject obj) {
            if (obj == null || obj.length() == 0) {
                return null;
            }
            java.util.Map<String, Object> restored = new java.util.LinkedHashMap<>();
            java.util.Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (key == null || !PORTABLE_BACKUP_KEYS.contains(key) || isSensitiveNonPortableKey(key)) {
                    return null;
                }
                Object rawEntry = obj.opt(key);
                if (!(rawEntry instanceof org.json.JSONObject)) {
                    return null;
                }
                org.json.JSONObject entry = (org.json.JSONObject) rawEntry;
                Object rawPresent = entry.opt("present");
                if (!(rawPresent instanceof Boolean)) {
                    return null;
                }
                boolean present = (Boolean) rawPresent;
                if (!present) {
                    if (entry.has("type") || entry.has("value") || entry.length() != 1) {
                        return null;
                    }
                    restored.put(key, SNAPSHOT_ABSENT);
                } else {
                    Object rawType = entry.opt("type");
                    if (!(rawType instanceof String)) {
                        return null;
                    }
                    String type = (String) rawType;
                    if (!entry.has("value") || entry.isNull("value") || entry.length() != 3) {
                        return null;
                    }
                    Object val = entry.opt("value");
                    if ("STRING".equals(type)) {
                        if (!PORTABLE_STRING_KEYS.contains(key) || !(val instanceof String)) {
                            return null;
                        }
                        if (((String) val).length() > MAX_PORTABLE_STRING_LENGTH) {
                            return null;
                        }
                        restored.put(key, val);
                    } else if ("INT".equals(type)) {
                        if (!PORTABLE_INT_KEYS.contains(key) || !(val instanceof Number) || (val instanceof Boolean)) {
                            return null;
                        }
                        Integer exact = toExactInt(val);
                        if (exact == null) {
                            return null;
                        }
                        restored.put(key, exact);
                    } else if ("BOOL".equals(type)) {
                        if (!PORTABLE_BOOLEAN_KEYS.contains(key) || !(val instanceof Boolean)) {
                            return null;
                        }
                        restored.put(key, val);
                    } else {
                        return null;
                    }
                }
            }
            return new PortableSnapshot(restored);
        }
    }

    @SuppressLint("StaticFieldLeak")
    private static VotData sInstance;
    private final Context mContext;
    private final android.content.SharedPreferences mVotPrefs;
    private final com.liskovsoft.smartyoutubetv2.common.oauth.YandexOAuthTokenStore mTokenStore;
    private volatile BatchCommitter mBatchCommitter = android.content.SharedPreferences.Editor::commit;
    private volatile PortableApplyOutcome mLastPortableApplyOutcome;

    private VotData(Context context) {
        super(context.getApplicationContext(), PREFS_NAME);
        mContext = context.getApplicationContext();
        mVotPrefs = mContext != null ? mContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) : null;
        mTokenStore = com.liskovsoft.smartyoutubetv2.common.oauth.YandexOAuthTokenStore.instance(context.getApplicationContext());
        mTokenStore.migrateFromLegacyPrefs(this);
    }

    @androidx.annotation.VisibleForTesting
    public void setBatchCommitterForTesting(BatchCommitter committer) {
        mBatchCommitter = committer != null ? committer : android.content.SharedPreferences.Editor::commit;
    }

    public PortableApplyOutcome getLastPortableApplyOutcome() {
        return mLastPortableApplyOutcome;
    }

    private android.content.SharedPreferences getPortableSharedPreferences() {
        return mVotPrefs;
    }

    public static VotData instance(Context context) {
        if (sInstance == null && context != null) {
            sInstance = new VotData(context);
        }
        return sInstance;
    }

    @androidx.annotation.VisibleForTesting
    public static synchronized void resetForTesting() {
        sInstance = null;
    }

    public String getOAuthToken() {
        return mTokenStore.getAccessToken();
    }

    public String getRefreshToken() {
        return mTokenStore.getRefreshToken();
    }

    public boolean hasRefreshToken() {
        return mTokenStore.hasRefreshToken();
    }

    public void setOAuthToken(String token) {
        setOAuthToken(token, 0);
    }

    /** The expiry is supplied by the broker; zero means unknown (manual or SDK token). */
    public void setOAuthToken(String token, long expiresInSeconds) {
        setOAuthTokens(token, null, expiresInSeconds);
    }

    public void setOAuthTokens(String accessToken, String refreshToken, long expiresInSeconds) {
        mTokenStore.saveTokens(accessToken, refreshToken, expiresInSeconds);
        if (mTokenStore.hasAccessToken()) {
            setLivelyVoiceEnabled(true);
        } else {
            setLivelyVoiceEnabled(false);
        }
    }

    public void clearOAuthToken() {
        mTokenStore.clear();
        setLivelyVoiceEnabled(false);
    }

    public void logoutYandex() {
        clearOAuthToken();
    }

    /**
     * Помечает OAuth-токен как отклонённый бэкендом (HTTP 401).
     *
     * ВАЖНО: токен НЕ удаляется из защищённого хранилища — пользователь может
     * исправить его или пройти повторную авторизацию через Яндекс ID.
     * Lively Voice выключается до нового подтверждения.
     *
     * @param rejectedToken токен, с которым был выполнен запрос. Если указан,
     *                      проверяется совпадение с текущим токеном, что защищает
     *                      от отклонения нового токена старым откликом.
     */
    public void markOAuthRejected(String rejectedToken) {
        mTokenStore.markRejected(rejectedToken);
        if (mTokenStore.getAuthState() == AuthState.REJECTED) {
            setLivelyVoiceEnabled(false);
        }
    }

    public void markOAuthRejected() {
        markOAuthRejected(null);
    }

    /**
     * Помечает OAuth-токен как подтверждённый (бэкенд принял его).
     * Вызывается при успешном получении Lively-перевода.
     *
     * @param confirmedToken токен, с которым был выполнен успешный запрос.
     *                       Если указан, проверяется совпадение с текущим токеном,
     *                       что защищает от подтверждения старым ответом уже заменённого токена.
     */
    public void markOAuthConfirmed(String confirmedToken) {
        mTokenStore.markConfirmed(confirmedToken);
    }

    public void markOAuthConfirmed() {
        markOAuthConfirmed(null);
    }

    public boolean hasOAuthToken() {
        return mTokenStore.hasAccessToken();
    }

    /** @return текущее состояние авторизации OAuth */
    public AuthState getAuthState() {
        return mTokenStore.getAuthState();
    }

    public boolean isLivelyVoiceEnabled() {
        return hasOAuthToken() && (!isOAuthTokenExpired() || hasRefreshToken()) && getBoolean(LIVELY_VOICE, true);
    }

    public boolean isOAuthTokenExpired() {
        return mTokenStore.isExpired();
    }

    public String getRawLegacyToken() {
        return getString(OAUTH_TOKEN, "");
    }

    public long getRawLegacyExpiresAt() {
        return getLong(OAUTH_EXPIRES_AT, 0);
    }

    public void clearRawLegacyToken() {
        putString(OAUTH_TOKEN, "");
        putLong(OAUTH_EXPIRES_AT, 0);
    }

    public void setLivelyVoiceEnabled(boolean enabled) {
        putBoolean(LIVELY_VOICE, enabled);
    }

    public static final String VOICE_ID_STANDARD = "standard";
    public static final String VOICE_ID_LIVE = "live";
    private static final String SELECTED_VOICE_ID = "selected_voice_actor_id";

    public String getSelectedVoiceId() {
        String id = getString(SELECTED_VOICE_ID, null);
        if (id != null) {
            return id;
        }
        return isLivelyVoiceEnabled() ? VOICE_ID_LIVE : VOICE_ID_STANDARD;
    }

    public void setSelectedVoiceId(String voiceId) {
        putString(SELECTED_VOICE_ID, voiceId);
        setLivelyVoiceEnabled(VOICE_ID_LIVE.equals(voiceId));
    }

    public boolean isOnboardingShown() {
        return getBoolean(PREF_ONBOARDING_SHOWN, false);
    }

    public void setOnboardingShown(boolean shown) {
        putBoolean(PREF_ONBOARDING_SHOWN, shown);
    }

    public boolean isPlayerHintShown() {
        return getBoolean(PREF_PLAYER_HINT_SHOWN, false);
    }

    public void setPlayerHintShown(boolean shown) {
        putBoolean(PREF_PLAYER_HINT_SHOWN, shown);
    }

    /** YouTube/original track level while translation plays (0–100%). */
    public int getOriginalVolumePercent() {
        return clampPercent(getInt(ORIGINAL_VOLUME_PERCENT, DEFAULT_ORIGINAL_VOLUME_PERCENT));
    }

    public void setOriginalVolumePercent(int percent) {
        putInt(ORIGINAL_VOLUME_PERCENT, clampPercent(percent));
    }

    /** Russian voice-over level (0–100%). */
    public int getTranslationVolumePercent() {
        return clampPercent(getInt(TRANSLATION_VOLUME_PERCENT, DEFAULT_TRANSLATION_VOLUME_PERCENT));
    }

    public void setTranslationVolumePercent(int percent) {
        putInt(TRANSLATION_VOLUME_PERCENT, clampPercent(percent));
    }

    public boolean isAutoVolumeEnabled() {
        return getBoolean(AUTO_VOLUME_ENABLED, true);
    }

    public void setAutoVolumeEnabled(boolean enabled) {
        putBoolean(AUTO_VOLUME_ENABLED, enabled);
    }

    public boolean isSmartDuckingEnabled() {
        return getBoolean(SMART_DUCKING_ENABLED, true);
    }

    public void setSmartDuckingEnabled(boolean enabled) {
        putBoolean(SMART_DUCKING_ENABLED, enabled);
    }

    public boolean isSyncVolumeEnabled() {
        return getBoolean(SYNC_VOLUME_ENABLED, false);
    }

    public void setSyncVolumeEnabled(boolean enabled) {
        putBoolean(SYNC_VOLUME_ENABLED, enabled);
    }

    public boolean isAudioBoosterEnabled() {
        return getBoolean(AUDIO_BOOSTER_ENABLED, false);
    }

    public void setAudioBoosterEnabled(boolean enabled) {
        putBoolean(AUDIO_BOOSTER_ENABLED, enabled);
    }

    public int getAudioBoosterPercent() {
        int percent = getInt(AUDIO_BOOSTER_PERCENT, 100);
        return Math.max(100, Math.min(300, percent));
    }

    public void setAudioBoosterPercent(int percent) {
        putInt(AUDIO_BOOSTER_PERCENT, Math.max(100, Math.min(300, percent)));
    }

    public boolean isAutoTranslateEnabled() {
        return getBoolean(AUTO_TRANSLATE, false);
    }

    public void setAutoTranslateEnabled(boolean enabled) {
        putBoolean(AUTO_TRANSLATE, enabled);
    }

    public boolean isAutoSubtitlesEnabled() {
        return getBoolean(AUTO_SUBTITLES_ENABLED, false);
    }

    public void setAutoSubtitlesEnabled(boolean enabled) {
        putBoolean(AUTO_SUBTITLES_ENABLED, enabled);
    }

    public boolean isSubtitleSmartLayoutEnabled() {
        return getBoolean(SUBTITLE_SMART_LAYOUT_ENABLED, true);
    }

    public void setSubtitleSmartLayoutEnabled(boolean enabled) {
        putBoolean(SUBTITLE_SMART_LAYOUT_ENABLED, enabled);
    }

    public boolean isSubtitleHighlightWordsEnabled() {
        return getBoolean(SUBTITLE_HIGHLIGHT_WORDS_ENABLED, false);
    }

    public void setSubtitleHighlightWordsEnabled(boolean enabled) {
        putBoolean(SUBTITLE_HIGHLIGHT_WORDS_ENABLED, enabled);
    }

    public String getPreferredSubtitleLanguage() {
        return getString(PREFERRED_SUBTITLE_LANGUAGE, "auto");
    }

    public void setPreferredSubtitleLanguage(String language) {
        putString(PREFERRED_SUBTITLE_LANGUAGE, language != null ? language : "auto");
    }

    public String getDontTranslateLanguagesRaw() {
        return getString(DONT_TRANSLATE_LANGUAGES, "ru");
    }

    public void setDontTranslateLanguagesRaw(String languages) {
        putString(DONT_TRANSLATE_LANGUAGES, languages != null ? languages : "ru");
    }

    /**
     * Whether to automatically start translation audio once preparation is complete.
     * Defaults to true.
     */
    public boolean isAutoActivateReadyTranslation() {
        return getBoolean(AUTO_ACTIVATE_READY_TRANSLATION, true);
    }

    public void setAutoActivateReadyTranslation(boolean enabled) {
        putBoolean(AUTO_ACTIVATE_READY_TRANSLATION, enabled);
    }

    public boolean isPauseWhilePreparingTranslation() {
        return getBoolean(PAUSE_WHILE_PREPARING_TRANSLATION, false);
    }

    public void setPauseWhilePreparingTranslation(boolean enabled) {
        putBoolean(PAUSE_WHILE_PREPARING_TRANSLATION, enabled);
    }

    /**
     * Target language for VOT. For Russian locale defaults to "ru".
     */
    public String getTargetLanguage() {
        String saved = getString(TARGET_LANGUAGE, null);
        if (!TextUtils.isEmpty(saved)) {
            return saved;
        }
        if (mContext != null) {
            String appLang = com.liskovsoft.sharedutils.locale.LocaleUtility.getCurrentLanguage(mContext);
            if ("ru".equalsIgnoreCase(appLang) || "rus".equalsIgnoreCase(appLang)) {
                return "ru";
            }
        }
        return "ru";
    }

    public void setTargetLanguage(String language) {
        putString(TARGET_LANGUAGE, language != null ? language.trim().toLowerCase(java.util.Locale.US) : "");
    }

    /**
     * Original (source) language override for VOT. Defaults to "auto".
     */
    public String getSourceLanguage() {
        String saved = getString(SOURCE_LANGUAGE, null);
        String normalized = com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.normalizeToRequestLang(saved);
        return normalized != null ? normalized : com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.LANG_AUTO;
    }

    public void setSourceLanguage(String language) {
        String normalized = com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.normalizeToRequestLang(language);
        putString(SOURCE_LANGUAGE, normalized != null ? normalized : com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.LANG_AUTO);
    }

    public boolean isPreferYoutubeAutoDub() {
        return getBoolean(PREFER_YOUTUBE_AUTO_DUB, false);
    }

    public void setPreferYoutubeAutoDub(boolean enabled) {
        putBoolean(PREFER_YOUTUBE_AUTO_DUB, enabled);
    }

    public float getOriginalVolumeMultiplier() {
        return com.liskovsoft.smartyoutubetv2.common.vox.audio.VoxAudioTaper.toPerceptualOriginalVolumeMultiplier(getOriginalVolumePercent());
    }

    public float getSmartDuckingStrength01() {
        return Math.max(0f, Math.min(1f, 1.0f - getOriginalVolumeMultiplier()));
    }

    public float getTranslationVolumeMultiplier() {
        return com.liskovsoft.smartyoutubetv2.common.vox.audio.VoxAudioTaper.toPerceptualTranslationVolumeMultiplier(getTranslationVolumePercent());
    }

    public boolean isVoxProxyEnabled() {
        return getBoolean(VOX_PROXY_ENABLED, false);
    }

    public void setVoxProxyEnabled(boolean enabled) {
        putBoolean(VOX_PROXY_ENABLED, enabled);
        com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxHttpClientFactory.invalidateCache();
    }

    public com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig.Type getVoxProxyType() {
        String typeStr = getString(VOX_PROXY_TYPE, com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig.Type.HTTP.name());
        try {
            return com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig.Type.valueOf(typeStr);
        } catch (Exception e) {
            return com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig.Type.HTTP;
        }
    }

    public void setVoxProxyType(com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig.Type type) {
        putString(VOX_PROXY_TYPE, type != null ? type.name() : com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig.Type.HTTP.name());
        com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxHttpClientFactory.invalidateCache();
    }

    public String getVoxProxyHost() {
        return getString(VOX_PROXY_HOST, "");
    }

    public void setVoxProxyHost(String host) {
        putString(VOX_PROXY_HOST, host != null ? host.trim() : "");
        com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxHttpClientFactory.invalidateCache();
    }

    public int getVoxProxyPort() {
        return getInt(VOX_PROXY_PORT, 8080);
    }

    public void setVoxProxyPort(int port) {
        putInt(VOX_PROXY_PORT, port);
        com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxHttpClientFactory.invalidateCache();
    }

    public String getVoxProxyUsername() {
        return getString(VOX_PROXY_USERNAME, "");
    }

    public void setVoxProxyUsername(String username) {
        putString(VOX_PROXY_USERNAME, username != null ? username.trim() : "");
        com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxHttpClientFactory.invalidateCache();
    }

    public String getVoxProxyPassword() {
        return getString(VOX_PROXY_PASSWORD, "");
    }

    public void setVoxProxyPassword(String password) {
        putString(VOX_PROXY_PASSWORD, password != null ? password : "");
        com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxHttpClientFactory.invalidateCache();
    }

    public com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig getVoxProxyConfig() {
        return new com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig(
                isVoxProxyEnabled(),
                getVoxProxyType(),
                getVoxProxyHost(),
                getVoxProxyPort(),
                getVoxProxyUsername(),
                getVoxProxyPassword()
        );
    }

    public void setVoxProxyConfig(com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxProxyConfig config) {
        if (config == null || !config.isEnabled()) {
            setVoxProxyEnabled(false);
            if (config != null) {
                setVoxProxyType(config.getType());
                setVoxProxyHost(config.getHost());
                setVoxProxyPort(config.getPort());
                setVoxProxyUsername(config.getUsername());
                setVoxProxyPassword(config.getPassword());
            }
        } else {
            setVoxProxyType(config.getType());
            setVoxProxyHost(config.getHost());
            setVoxProxyPort(config.getPort());
            setVoxProxyUsername(config.getUsername());
            setVoxProxyPassword(config.getPassword());
            setVoxProxyEnabled(config.isEnabled());
        }
        com.liskovsoft.smartyoutubetv2.common.vox.proxy.VoxHttpClientFactory.invalidateCache();
    }

    public static final String VOT_POST_WATCH_ACTION = "vot_post_watch_action";
    public static final int POST_WATCH_DO_NOTHING = 0;
    public static final int POST_WATCH_OFFER_DELETE = 1;

    private static final String VOX_DEVICE_PROFILE_JSON = "vox_device_profile_json";
    private static final String VOX_CODEC_POLICY_MODE = "vox_codec_policy_mode";
    private static final String VOX_MAX_QUALITY_HEIGHT = "vox_max_quality_height";
    private static final String VOX_PREFERRED_VIDEO_CODEC = "vox_preferred_video_codec";
    private static final String VOX_PREFERRED_AUDIO_CODEC = "vox_preferred_audio_codec";
    private static final String VOX_PASSTHROUGH_ENABLED = "vox_passthrough_enabled";
    private static final String VOX_COMPATIBILITY_SCAN_COMPLETED = "vox_compatibility_scan_completed";
    private static final String VOX_MANUAL_OVERRIDE = "vox_manual_override";
    private static final String VOX_LAST_APPLIED_PROFILE = "vox_last_applied_profile";
    private static final String VOX_PLAYBACK_HEALTH_AGGREGATE_JSON = "vox_playback_health_aggregate_json";

    public String getPlaybackHealthAggregateJson() {
        return getString(VOX_PLAYBACK_HEALTH_AGGREGATE_JSON, "");
    }

    public void setPlaybackHealthAggregateJson(String json) {
        putString(VOX_PLAYBACK_HEALTH_AGGREGATE_JSON, json != null ? json : "");
    }

    public void clearPlaybackHealthAggregate() {
        putString(VOX_PLAYBACK_HEALTH_AGGREGATE_JSON, "");
    }

    public boolean isManualOverride() {
        return getBoolean(VOX_MANUAL_OVERRIDE, false);
    }

    public void setManualOverride(boolean override) {
        putBoolean(VOX_MANUAL_OVERRIDE, override);
    }

    public String getLastAppliedRecommendedProfile() {
        return getString(VOX_LAST_APPLIED_PROFILE, "");
    }

    public void setLastAppliedRecommendedProfile(String profile) {
        putString(VOX_LAST_APPLIED_PROFILE, profile != null ? profile : "");
    }

    public boolean isDeleteAfterWatchingEnabled() {
        return getPostWatchAction() == POST_WATCH_OFFER_DELETE;
    }

    public int getPostWatchAction() {
        return getInt(VOT_POST_WATCH_ACTION, POST_WATCH_DO_NOTHING);
    }

    public void setPostWatchAction(int action) {
        putInt(VOT_POST_WATCH_ACTION, action);
    }

    public String getCachedDeviceProfile() {
        return getString(VOX_DEVICE_PROFILE_JSON, "");
    }

    public void setCachedDeviceProfile(String json) {
        putString(VOX_DEVICE_PROFILE_JSON, json != null ? json : "");
    }

    public void clearCachedDeviceProfile() {
        putString(VOX_DEVICE_PROFILE_JSON, "");
    }

    public String getCodecPolicyMode() {
        return getString(VOX_CODEC_POLICY_MODE, "auto");
    }

    public void setCodecPolicyMode(String mode) {
        putString(VOX_CODEC_POLICY_MODE, mode != null ? mode : "auto");
    }

    public int getMaxQualityHeight() {
        return getInt(VOX_MAX_QUALITY_HEIGHT, 0);
    }

    public void setMaxQualityHeight(int height) {
        putInt(VOX_MAX_QUALITY_HEIGHT, height);
    }

    public String getPreferredVideoCodec() {
        return getString(VOX_PREFERRED_VIDEO_CODEC, "auto");
    }

    public void setPreferredVideoCodec(String codec) {
        putString(VOX_PREFERRED_VIDEO_CODEC, codec != null ? codec : "auto");
    }

    public String getPreferredAudioCodec() {
        return getString(VOX_PREFERRED_AUDIO_CODEC, "auto");
    }

    public void setPreferredAudioCodec(String codec) {
        putString(VOX_PREFERRED_AUDIO_CODEC, codec != null ? codec : "auto");
    }

    public boolean isPassthroughEnabled() {
        return getBoolean(VOX_PASSTHROUGH_ENABLED, true);
    }

    public void setPassthroughEnabled(boolean enabled) {
        putBoolean(VOX_PASSTHROUGH_ENABLED, enabled);
    }

    public boolean isCompatibilityScanCompleted() {
        return getBoolean(VOX_COMPATIBILITY_SCAN_COMPLETED, false);
    }

    public void setCompatibilityScanCompleted(boolean completed) {
        putBoolean(VOX_COMPATIBILITY_SCAN_COMPLETED, completed);
    }

    private static String normalizeToken(String token) {
        if (token == null) {
            return "";
        }
        return token.trim().replaceAll("\\s+", "");
    }

    private static int clampPercent(int percent) {
        return Math.max(0, Math.min(100, percent));
    }

    /**
     * Explicit allowlist of portable, non-secret VOT preferences safe for export/import (#118).
     * Excludes OAuth tokens, auth state, proxy credentials/hosts, voice IDs, and per-video caches.
     */
    public static final java.util.Set<String> PORTABLE_BACKUP_KEYS = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList(
                    SOURCE_LANGUAGE,
                    TARGET_LANGUAGE,
                    AUTO_TRANSLATE,
                    AUTO_ACTIVATE_READY_TRANSLATION,
                    PAUSE_WHILE_PREPARING_TRANSLATION,
                    PREFER_YOUTUBE_AUTO_DUB,
                    LIVELY_VOICE,
                    ORIGINAL_VOLUME_PERCENT,
                    TRANSLATION_VOLUME_PERCENT,
                    AUTO_VOLUME_ENABLED,
                    SMART_DUCKING_ENABLED,
                    SYNC_VOLUME_ENABLED,
                    AUDIO_BOOSTER_ENABLED,
                    AUDIO_BOOSTER_PERCENT,
                    AUTO_SUBTITLES_ENABLED,
                    SUBTITLE_SMART_LAYOUT_ENABLED,
                    SUBTITLE_HIGHLIGHT_WORDS_ENABLED,
                    PREFERRED_SUBTITLE_LANGUAGE,
                    DONT_TRANSLATE_LANGUAGES
            ))
    );

    public java.util.Map<String, Object> exportPortablePreferences() {
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        android.content.SharedPreferences sp = getPortableSharedPreferences();
        java.util.Map<String, ?> all = sp != null ? sp.getAll() : null;
        if (all == null) {
            return out;
        }
        for (String key : PORTABLE_BACKUP_KEYS) {
            if (all.containsKey(key) && all.get(key) != null) {
                out.put(key, all.get(key));
            }
        }
        return out;
    }

    public static final int PORTABLE_BACKUP_SCHEMA_VERSION = 1;
    private static final int MAX_PORTABLE_STRING_LENGTH = 256;
    public static final int MAX_PORTABLE_JSON_LENGTH = 65536;

    private static final java.util.Set<String> PORTABLE_STRING_KEYS = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList(
                    SOURCE_LANGUAGE,
                    TARGET_LANGUAGE,
                    PREFERRED_SUBTITLE_LANGUAGE,
                    DONT_TRANSLATE_LANGUAGES
            ))
    );

    private static final java.util.Set<String> PORTABLE_INT_KEYS = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList(
                    ORIGINAL_VOLUME_PERCENT,
                    TRANSLATION_VOLUME_PERCENT,
                    AUDIO_BOOSTER_PERCENT
            ))
    );

    private static final java.util.Set<String> PORTABLE_BOOLEAN_KEYS = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList(
                    AUTO_TRANSLATE,
                    AUTO_ACTIVATE_READY_TRANSLATION,
                    PAUSE_WHILE_PREPARING_TRANSLATION,
                    PREFER_YOUTUBE_AUTO_DUB,
                    LIVELY_VOICE,
                    AUTO_VOLUME_ENABLED,
                    SMART_DUCKING_ENABLED,
                    SYNC_VOLUME_ENABLED,
                    AUDIO_BOOSTER_ENABLED,
                    AUTO_SUBTITLES_ENABLED,
                    SUBTITLE_SMART_LAYOUT_ENABLED,
                    SUBTITLE_HIGHLIGHT_WORDS_ENABLED
            ))
    );

    public static final class PortableImportResult {
        private final boolean mValid;
        private final int mAppliedCount;
        private final String mErrorCode;
        private final java.util.Map<String, Object> mValidatedPreferences;

        private PortableImportResult(boolean valid, int appliedCount, String errorCode,
                                     java.util.Map<String, Object> validatedPreferences) {
            mValid = valid;
            mAppliedCount = appliedCount;
            mErrorCode = errorCode;
            mValidatedPreferences = validatedPreferences != null
                    ? java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(validatedPreferences))
                    : java.util.Collections.<String, Object>emptyMap();
        }

        public static PortableImportResult valid(java.util.Map<String, Object> validatedPreferences) {
            int count = validatedPreferences != null ? validatedPreferences.size() : 0;
            return new PortableImportResult(true, count, null, validatedPreferences);
        }

        public static PortableImportResult invalid(String errorCode) {
            return new PortableImportResult(false, 0, errorCode, null);
        }

        public boolean isValid() {
            return mValid;
        }

        public int getAppliedCount() {
            return mAppliedCount;
        }

        public String getErrorCode() {
            return mErrorCode;
        }

        public java.util.Map<String, Object> getValidatedPreferences() {
            return mValidatedPreferences;
        }
    }

    public static Integer toExactInt(Object val) {
        if (val instanceof Integer) {
            return (Integer) val;
        }
        if (val instanceof Byte || val instanceof Short) {
            return ((Number) val).intValue();
        }
        if (val instanceof Long) {
            long l = (Long) val;
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                return null;
            }
            return (int) l;
        }
        if (val instanceof Float || val instanceof Double) {
            double d = ((Number) val).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)
                    || d != Math.floor(d)
                    || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                return null;
            }
            return (int) d;
        }
        return null;
    }

    public static PortableImportResult parseAndValidatePortablePreferencesJson(String json) {
        if (json == null || json.length() > MAX_PORTABLE_JSON_LENGTH) {
            return PortableImportResult.invalid("null_or_oversize");
        }
        if (json.getBytes(java.nio.charset.Charset.forName("UTF-8")).length > MAX_PORTABLE_JSON_LENGTH) {
            return PortableImportResult.invalid("oversize_utf8");
        }
        String trimmed = json.trim();
        if (trimmed.isEmpty()) {
            return PortableImportResult.invalid("empty_json");
        }
        try {
            org.json.JSONTokener tokener = new org.json.JSONTokener(trimmed);
            Object rootObj = tokener.nextValue();
            if (!(rootObj instanceof org.json.JSONObject) || tokener.nextClean() != 0) {
                return PortableImportResult.invalid("malformed_json");
            }
            org.json.JSONObject root = (org.json.JSONObject) rootObj;
            if (!root.has("schemaVersion")) {
                return PortableImportResult.invalid("missing_schema_version");
            }
            Integer version = toExactInt(root.opt("schemaVersion"));
            if (version == null || version != PORTABLE_BACKUP_SCHEMA_VERSION) {
                return PortableImportResult.invalid("unsupported_schema_version");
            }
            Object rawPrefs = root.opt("preferences");
            if (!(rawPrefs instanceof org.json.JSONObject)) {
                return PortableImportResult.invalid("missing_preferences_object");
            }
            org.json.JSONObject prefsObj = (org.json.JSONObject) rawPrefs;
            java.util.Map<String, Object> validated = new java.util.LinkedHashMap<>();
            java.util.Iterator<String> keys = prefsObj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (key == null || !PORTABLE_BACKUP_KEYS.contains(key)) {
                    // Forward-compatible: unknown keys are allowed and skipped without error
                    continue;
                }
                Object val = prefsObj.opt(key);
                if (val == null || val == org.json.JSONObject.NULL) {
                    return PortableImportResult.invalid("null_known_preference:" + key);
                }
                if (PORTABLE_STRING_KEYS.contains(key)) {
                    if (!(val instanceof String)) {
                        return PortableImportResult.invalid("invalid_string_type:" + key);
                    }
                    if (((String) val).length() > MAX_PORTABLE_STRING_LENGTH) {
                        return PortableImportResult.invalid("string_too_long:" + key);
                    }
                    validated.put(key, val);
                } else if (PORTABLE_INT_KEYS.contains(key)) {
                    Integer exact = toExactInt(val);
                    if (exact == null) {
                        return PortableImportResult.invalid("invalid_integer_value:" + key);
                    }
                    validated.put(key, exact);
                } else if (PORTABLE_BOOLEAN_KEYS.contains(key)) {
                    if (!(val instanceof Boolean)) {
                        return PortableImportResult.invalid("invalid_boolean_type:" + key);
                    }
                    validated.put(key, val);
                } else {
                    return PortableImportResult.invalid("unmapped_portable_key:" + key);
                }
            }
            return PortableImportResult.valid(validated);
        } catch (org.json.JSONException e) {
            return PortableImportResult.invalid("malformed_json");
        }
    }

    private static String normalizeAndValidatePortableMap(java.util.Map<String, ?> imported,
                                                        java.util.Map<String, Object> outStaged) {
        if (imported == null || imported.isEmpty()) {
            return null;
        }
        for (java.util.Map.Entry<String, ?> entry : imported.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (key == null || !PORTABLE_BACKUP_KEYS.contains(key)) {
                continue;
            }
            if (val == null || val == org.json.JSONObject.NULL) {
                return "null_known_preference:" + key;
            }
            if (PORTABLE_STRING_KEYS.contains(key)) {
                if (!(val instanceof String)) {
                    return "invalid_string_type:" + key;
                }
                String s = (String) val;
                if (s.length() > MAX_PORTABLE_STRING_LENGTH) {
                    return "string_too_long:" + key;
                }
                if (SOURCE_LANGUAGE.equals(key)) {
                    String normalized = com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.normalizeToRequestLang(s);
                    outStaged.put(key, normalized != null ? normalized : com.liskovsoft.smartyoutubetv2.common.vox.language.VoxLanguagePolicy.LANG_AUTO);
                } else if (TARGET_LANGUAGE.equals(key)) {
                    outStaged.put(key, s.trim().toLowerCase(java.util.Locale.US));
                } else {
                    outStaged.put(key, s);
                }
            } else if (PORTABLE_INT_KEYS.contains(key)) {
                Integer exact = toExactInt(val);
                if (exact == null) {
                    return "invalid_integer_value:" + key;
                }
                if (AUDIO_BOOSTER_PERCENT.equals(key)) {
                    outStaged.put(key, Math.max(100, Math.min(300, exact)));
                } else {
                    outStaged.put(key, clampPercent(exact));
                }
            } else if (PORTABLE_BOOLEAN_KEYS.contains(key)) {
                if (!(val instanceof Boolean)) {
                    return "invalid_boolean_type:" + key;
                }
                outStaged.put(key, val);
            } else {
                return "unmapped_portable_key:" + key;
            }
        }
        return null;
    }

    private static PortableSnapshot captureSnapshotLocked(android.content.SharedPreferences prefs,
                                                          java.util.Collection<String> keys) {
        java.util.Map<String, Object> snap = new java.util.LinkedHashMap<>();
        java.util.Map<String, ?> all = prefs.getAll();
        for (String key : keys) {
            if (!prefs.contains(key) || all == null || !all.containsKey(key) || all.get(key) == null) {
                snap.put(key, SNAPSHOT_ABSENT);
            } else {
                snap.put(key, all.get(key));
            }
        }
        return new PortableSnapshot(snap);
    }

    private static void writeTypedEntry(android.content.SharedPreferences.Editor editor, String key, Object val) {
        if (val == SNAPSHOT_ABSENT || val == null) {
            editor.remove(key);
        } else if (val instanceof Boolean) {
            editor.putBoolean(key, (Boolean) val);
        } else if (val instanceof Integer) {
            editor.putInt(key, (Integer) val);
        } else if (val instanceof String) {
            editor.putString(key, (String) val);
        } else if (val instanceof Long) {
            editor.putLong(key, (Long) val);
        } else if (val instanceof Float) {
            editor.putFloat(key, (Float) val);
        }
    }

    private static boolean verifySnapshotStateLocked(android.content.SharedPreferences prefs,
                                                     PortableSnapshot snapshot) {
        java.util.Map<String, ?> all = prefs.getAll();
        for (java.util.Map.Entry<String, Object> entry : snapshot.mValues.entrySet()) {
            String key = entry.getKey();
            Object expected = entry.getValue();
            if (expected == SNAPSHOT_ABSENT) {
                if (prefs.contains(key)) {
                    return false;
                }
            } else {
                if (!prefs.contains(key) || all == null) {
                    return false;
                }
                Object actual = all.get(key);
                if (!expected.equals(actual)) {
                    return false;
                }
            }
        }
        return true;
    }

    public PortableSnapshot capturePortableSnapshot() {
        synchronized (PORTABLE_TX_LOCK) {
            android.content.SharedPreferences prefs = getPortableSharedPreferences();
            if (prefs == null) {
                return new PortableSnapshot(java.util.Collections.<String, Object>emptyMap());
            }
            return captureSnapshotLocked(prefs, PORTABLE_BACKUP_KEYS);
        }
    }

    public boolean restorePortableSnapshot(PortableSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        synchronized (PORTABLE_TX_LOCK) {
            android.content.SharedPreferences prefs = getPortableSharedPreferences();
            if (prefs == null) {
                return false;
            }
            if (snapshot.mValues.isEmpty()) {
                return true;
            }
            android.content.SharedPreferences.Editor rollbackEditor = prefs.edit();
            for (java.util.Map.Entry<String, Object> entry : snapshot.mValues.entrySet()) {
                writeTypedEntry(rollbackEditor, entry.getKey(), entry.getValue());
            }
            boolean committed = false;
            try {
                committed = mBatchCommitter.commit(rollbackEditor);
            } catch (Exception ignored) {
                committed = false;
            }
            return committed && verifySnapshotStateLocked(prefs, snapshot);
        }
    }

    public boolean verifyPortableSnapshot(PortableSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        synchronized (PORTABLE_TX_LOCK) {
            android.content.SharedPreferences prefs = getPortableSharedPreferences();
            if (prefs == null) {
                return false;
            }
            if (snapshot.mValues.isEmpty()) {
                return true;
            }
            return verifySnapshotStateLocked(prefs, snapshot);
        }
    }

    public PortableApplyOutcome applyPortablePreferencesTransactional(java.util.Map<String, ?> imported) {
        synchronized (PORTABLE_TX_LOCK) {
            java.util.Map<String, Object> staged = new java.util.LinkedHashMap<>();
            String validationError = normalizeAndValidatePortableMap(imported, staged);
            if (validationError != null) {
                PortableApplyOutcome outcome = new PortableApplyOutcome(
                        PortableApplyOutcome.Status.NO_MUTATION, 0, false, false, validationError);
                mLastPortableApplyOutcome = outcome;
                return outcome;
            }
            if (staged.isEmpty()) {
                PortableApplyOutcome outcome = new PortableApplyOutcome(
                        PortableApplyOutcome.Status.COMPLETE, 0, false, false, null);
                mLastPortableApplyOutcome = outcome;
                return outcome;
            }
            android.content.SharedPreferences prefs = getPortableSharedPreferences();
            if (prefs == null) {
                PortableApplyOutcome outcome = new PortableApplyOutcome(
                        PortableApplyOutcome.Status.NO_MUTATION, 0, false, false, "missing_shared_prefs");
                mLastPortableApplyOutcome = outcome;
                return outcome;
            }

            PortableSnapshot priorSnapshot = captureSnapshotLocked(prefs, staged.keySet());

            android.content.SharedPreferences.Editor editor = prefs.edit();
            for (java.util.Map.Entry<String, Object> entry : staged.entrySet()) {
                writeTypedEntry(editor, entry.getKey(), entry.getValue());
            }

            boolean committed = false;
            boolean commitThrew = false;
            try {
                committed = mBatchCommitter.commit(editor);
            } catch (Exception t) {
                commitThrew = true;
            }

            if (committed) {
                PortableApplyOutcome outcome = new PortableApplyOutcome(
                        PortableApplyOutcome.Status.COMPLETE, staged.size(), false, false, null);
                mLastPortableApplyOutcome = outcome;
                return outcome;
            }

            android.content.SharedPreferences.Editor rollbackEditor = prefs.edit();
            for (java.util.Map.Entry<String, Object> entry : priorSnapshot.mValues.entrySet()) {
                writeTypedEntry(rollbackEditor, entry.getKey(), entry.getValue());
            }
            boolean rollbackCommitted = false;
            try {
                rollbackCommitted = mBatchCommitter.commit(rollbackEditor);
            } catch (Exception ignored) {
                rollbackCommitted = false;
            }
            boolean rollbackVerified = rollbackCommitted && verifySnapshotStateLocked(prefs, priorSnapshot);
            String errCode = commitThrew ? "BATCH_COMMIT_EXCEPTION" : "BATCH_COMMIT_FAILED";
            PortableApplyOutcome outcome;
            if (rollbackVerified) {
                outcome = new PortableApplyOutcome(
                        PortableApplyOutcome.Status.ROLLED_BACK, 0, true, true, errCode);
            } else {
                outcome = new PortableApplyOutcome(
                        PortableApplyOutcome.Status.RECOVERY_REQUIRED, 0, true, false,
                        "PORTABLE_ROLLBACK_FAILED");
            }
            mLastPortableApplyOutcome = outcome;
            return outcome;
        }
    }

    public int applyValidatedPortablePreferences(PortableImportResult result) {
        if (result == null || !result.isValid()) {
            mLastPortableApplyOutcome = new PortableApplyOutcome(
                    PortableApplyOutcome.Status.NO_MUTATION, 0, false, false,
                    result != null ? result.getErrorCode() : "null_import_result");
            return -1;
        }
        PortableApplyOutcome outcome = applyPortablePreferencesTransactional(result.getValidatedPreferences());
        return outcome.isComplete() ? outcome.getAppliedCount() : -1;
    }

    private static java.util.Map<String, Object> filterAndNormalizeValidPortableMap(java.util.Map<String, ?> imported) {
        java.util.Map<String, Object> filtered = new java.util.LinkedHashMap<>();
        if (imported == null || imported.isEmpty()) {
            return filtered;
        }
        for (java.util.Map.Entry<String, ?> entry : imported.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (key == null || val == null || !PORTABLE_BACKUP_KEYS.contains(key)) {
                continue;
            }
            if (PORTABLE_STRING_KEYS.contains(key)) {
                if (!(val instanceof String) || ((String) val).length() > MAX_PORTABLE_STRING_LENGTH) {
                    continue;
                }
                filtered.put(key, val);
            } else if (PORTABLE_INT_KEYS.contains(key)) {
                Integer exact = toExactInt(val);
                if (exact == null) {
                    continue;
                }
                filtered.put(key, exact);
            } else if (PORTABLE_BOOLEAN_KEYS.contains(key)) {
                if (!(val instanceof Boolean)) {
                    continue;
                }
                filtered.put(key, val);
            }
        }
        return filtered;
    }

    public int importPortablePreferences(java.util.Map<String, ?> imported) {
        java.util.Map<String, Object> filtered = filterAndNormalizeValidPortableMap(imported);
        PortableApplyOutcome outcome = applyPortablePreferencesTransactional(filtered);
        return outcome.isComplete() ? outcome.getAppliedCount() : -1;
    }

    public String exportPortablePreferencesJson() {
        org.json.JSONObject root = new org.json.JSONObject();
        try {
            root.put("schemaVersion", PORTABLE_BACKUP_SCHEMA_VERSION);
            org.json.JSONObject prefs = new org.json.JSONObject();
            for (java.util.Map.Entry<String, Object> entry : exportPortablePreferences().entrySet()) {
                prefs.put(entry.getKey(), entry.getValue());
            }
            root.put("preferences", prefs);
            return root.toString(2);
        } catch (org.json.JSONException e) {
            return "{}";
        }
    }

    public int importPortablePreferencesJson(String json) {
        PortableImportResult parsed = parseAndValidatePortablePreferencesJson(json);
        if (!parsed.isValid()) {
            mLastPortableApplyOutcome = new PortableApplyOutcome(
                    PortableApplyOutcome.Status.NO_MUTATION, 0, false, false, parsed.getErrorCode());
            return -1;
        }
        return applyValidatedPortablePreferences(parsed);
    }
}