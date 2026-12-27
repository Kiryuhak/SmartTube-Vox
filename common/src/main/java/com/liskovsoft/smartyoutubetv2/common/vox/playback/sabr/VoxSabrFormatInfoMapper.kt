package com.liskovsoft.smartyoutubetv2.common.vox.playback.sabr

import android.util.Base64
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.google.protobuf.ByteString
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import com.newtube.sabr.SabrStreamInfo
import java.util.Locale

/**
 * Typed immutable conversion from SmartTube [MediaItemFormatInfo] to Media3 [SabrStreamInfo].
 *
 * Policy:
 * - Never invents missing fields, derives privileges from URLs, or duplicates credentials.
 * - Rejects unplayable/policy-denied descriptors with [VoxSabrMappingResult.PolicyDenied].
 * - Routes Live/DVR, VOT, Voice Boost, subtitles, OTF, or incomplete/unsupported descriptors
 *   to [VoxSabrMappingResult.LegacyFallback] with an explicit reason.
 */
@UnstableApi
object VoxSabrFormatInfoMapper {

    private const val MAX_VOD_DURATION_SECONDS = 7L * 24L * 3600L

    sealed class VoxSabrMappingResult {
        data class Eligible(
            val streamInfo: SabrStreamInfo,
            val mediaUri: String
        ) : VoxSabrMappingResult()

        data class LegacyFallback(val reason: String) : VoxSabrMappingResult()

        data class PolicyDenied(val reason: String) : VoxSabrMappingResult()
    }

    @JvmStatic
    @JvmOverloads
    fun mapVod(
        formatInfo: MediaItemFormatInfo?,
        hasActiveVotRequirement: Boolean = false,
        voiceBoostEnabled: Boolean = false,
        subtitlesRequired: Boolean = false
    ): VoxSabrMappingResult {
        if (formatInfo == null) {
            return VoxSabrMappingResult.LegacyFallback("null_format_info")
        }
        if (formatInfo.isUnplayable || formatInfo.isUnknownError) {
            return VoxSabrMappingResult.PolicyDenied(
                formatInfo.playabilityReason?.takeIf { it.isNotBlank() } ?: "format_unplayable"
            )
        }
        if (!formatInfo.paidContentText.isNullOrBlank()) {
            return VoxSabrMappingResult.PolicyDenied("paid_or_protected_content")
        }
        if (!formatInfo.containsSabrFormats()) {
            return VoxSabrMappingResult.LegacyFallback("not_sabr_formats")
        }
        if (formatInfo.isLive || formatInfo.isLiveContent || formatInfo.isLiveDvrEnabled) {
            return VoxSabrMappingResult.LegacyFallback("LIVE_OR_DVR_REQUIRES_LEGACY")
        }
        if (hasActiveVotRequirement) {
            return VoxSabrMappingResult.LegacyFallback("VOT_REQUIRES_LEGACY")
        }
        if (voiceBoostEnabled) {
            return VoxSabrMappingResult.LegacyFallback("VOICE_BOOST_REQUIRES_LEGACY")
        }
        if (subtitlesRequired) {
            return VoxSabrMappingResult.LegacyFallback("SUBTITLES_REQUIRE_LEGACY")
        }

        val videoId = formatInfo.videoId?.trim() ?: ""
        if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) {
            return VoxSabrMappingResult.LegacyFallback("invalid_or_missing_video_id")
        }

        val durationSec = formatInfo.lengthSeconds?.trim()?.toLongOrNull() ?: -1L
        if (durationSec <= 0L || durationSec > MAX_VOD_DURATION_SECONDS) {
            return VoxSabrMappingResult.LegacyFallback("invalid_or_missing_duration")
        }
        val durationUs = durationSec * 1_000_000L

        val endpoint = formatInfo.serverAbrStreamingUrl?.trim()
        if (endpoint.isNullOrEmpty()) {
            return VoxSabrMappingResult.LegacyFallback("missing_sabr_endpoint")
        }
        val encodedConfig = formatInfo.videoPlaybackUstreamerConfig?.trim()
        if (encodedConfig.isNullOrEmpty()) {
            return VoxSabrMappingResult.LegacyFallback("missing_ustreamer_config")
        }

        val clientInfo = formatInfo.clientInfo
        val clientName = clientInfo?.clientName?.trim()
        val clientVersion = clientInfo?.clientVersion?.trim()
        if (clientName.isNullOrEmpty() || clientVersion.isNullOrEmpty()) {
            return VoxSabrMappingResult.LegacyFallback("missing_sabr_client_info")
        }

        val poTokenBytes: ByteString? = formatInfo.poToken?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            try {
                ByteString.copyFrom(Base64.decode(raw, Base64.URL_SAFE or Base64.NO_WRAP))
            } catch (_: IllegalArgumentException) {
                return VoxSabrMappingResult.LegacyFallback("invalid_po_token")
            }
        }

        val adaptiveFormats = formatInfo.adaptiveFormats ?: emptyList()
        val tracks = ArrayList<SabrStreamInfo.Track>()
        var hasVideo = false
        var hasAudio = false
        var sawVoiceBoostTrack = false
        for (mf in adaptiveFormats) {
            if (mf == null || mf.formatType != MediaFormat.FORMAT_TYPE_SABR) {
                continue
            }
            if (mf.isVb) {
                sawVoiceBoostTrack = true
                // Stable Volume / Voice Boost track is optional when Voice Boost is OFF;
                // skip it rather than forcing Legacy unless no non-VB audio track exists.
                continue
            }
            if (mf.isOtf) {
                return VoxSabrMappingResult.LegacyFallback("OTF_REQUIRES_LEGACY")
            }
            val mappedTrack = mapTrack(mf)
                ?: return VoxSabrMappingResult.LegacyFallback("unsupported_or_incomplete_sabr_track")
            if (mappedTrack.type == C.TRACK_TYPE_VIDEO) hasVideo = true
            if (mappedTrack.type == C.TRACK_TYPE_AUDIO) hasAudio = true
            tracks.add(mappedTrack)
        }

        if (!hasAudio && sawVoiceBoostTrack) {
            return VoxSabrMappingResult.LegacyFallback("VOICE_BOOST_TRACK_REQUIRES_LEGACY")
        }
        if (tracks.isEmpty() || !hasVideo || !hasAudio) {
            return VoxSabrMappingResult.LegacyFallback("missing_required_av_tracks")
        }

        return try {
            val streamInfo = SabrStreamInfo(
                videoId,
                durationUs,
                endpoint,
                encodedConfig,
                clientName,
                clientVersion,
                clientInfo.osName?.trim()?.takeIf { it.isNotEmpty() },
                clientInfo.osVersion?.trim()?.takeIf { it.isNotEmpty() },
                tracks,
                poTokenBytes,
                false,
                1,
                1
            )
            VoxSabrMappingResult.Eligible(streamInfo, streamInfo.endpoint.toString())
        } catch (_: IllegalArgumentException) {
            VoxSabrMappingResult.LegacyFallback("invalid_sabr_stream_descriptor")
        }
    }

    private fun mapTrack(mf: MediaFormat): SabrStreamInfo.Track? {
        val itag = mf.iTag?.trim()?.toIntOrNull() ?: return null
        val lmt = mf.lmt?.trim()?.toLongOrNull() ?: return null
        if (itag <= 0 || lmt <= 0L) return null

        val rawMime = mf.mimeType?.trim() ?: return null
        val containerMime = rawMime.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (containerMime != MimeTypes.VIDEO_MP4 &&
            containerMime != MimeTypes.AUDIO_MP4 &&
            containerMime != MimeTypes.VIDEO_WEBM &&
            containerMime != MimeTypes.AUDIO_WEBM
        ) {
            return null
        }

        val codecs = extractCodecs(rawMime) ?: return null
        val sampleMime = MimeTypes.getMediaMimeType(codecs) ?: return null

        val isVideoContainer = containerMime == MimeTypes.VIDEO_MP4 || containerMime == MimeTypes.VIDEO_WEBM
        val isAudioContainer = containerMime == MimeTypes.AUDIO_MP4 || containerMime == MimeTypes.AUDIO_WEBM
        if (isVideoContainer && !MimeTypes.isVideo(sampleMime)) return null
        if (isAudioContainer && !MimeTypes.isAudio(sampleMime)) return null

        val trackType = MimeTypes.getTrackType(sampleMime)
        if (trackType != C.TRACK_TYPE_VIDEO && trackType != C.TRACK_TYPE_AUDIO) {
            return null
        }

        val builder = Format.Builder()
            .setId(itag.toString())
            .setContainerMimeType(containerMime)
            .setSampleMimeType(sampleMime)
            .setCodecs(codecs)

        val bitrate = mf.bitrate?.trim()?.toIntOrNull() ?: Format.NO_VALUE
        if (bitrate > 0) {
            builder.setAverageBitrate(bitrate).setPeakBitrate(bitrate)
        }
        if (trackType == C.TRACK_TYPE_VIDEO) {
            if ((mf.width > 0 && mf.height <= 0) || (mf.width <= 0 && mf.height > 0)) {
                return null
            }
            if (mf.width > 0 && mf.height > 0) {
                builder.setWidth(mf.width).setHeight(mf.height)
            }
            val fps = mf.fps?.trim()?.toFloatOrNull() ?: Format.NO_VALUE.toFloat()
            if (fps > 0f) {
                builder.setFrameRate(fps)
            }
        } else {
            val lang = mf.language?.trim()?.takeIf { it.isNotEmpty() }
            if (lang != null) {
                builder.setLanguage(lang)
            }
        }

        return try {
            SabrStreamInfo.Track(
                builder.build(),
                lmt,
                mf.xtags?.takeIf { it.isNotEmpty() },
                mf.audioTrackId?.takeIf { it.isNotEmpty() },
                mf.isDrc
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun extractCodecs(rawMime: String): String? {
        val idx = rawMime.indexOf("codecs=", ignoreCase = true)
        if (idx < 0) return null
        val rest = rawMime.substring(idx + "codecs=".length).trim()
        val unquoted = if (rest.startsWith("\"")) {
            rest.substring(1).substringBefore('"')
        } else {
            rest.substringBefore(';')
        }
        return unquoted.trim().takeIf { it.isNotEmpty() }
    }
}
