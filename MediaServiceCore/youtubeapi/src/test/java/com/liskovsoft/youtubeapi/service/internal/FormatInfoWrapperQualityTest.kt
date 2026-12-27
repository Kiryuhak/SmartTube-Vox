package com.liskovsoft.youtubeapi.service.internal

import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.lang.reflect.Proxy

class FormatInfoWrapperQualityTest {

    private fun fakeFormatInfo(
        videoId: String,
        unplayable: Boolean = false,
        hasDash: Boolean = false,
        hasSabr: Boolean = false,
        hasDashUrl: Boolean = false,
        hasHlsUrl: Boolean = false,
        hasUrlFormats: Boolean = false
    ): MediaItemFormatInfo {
        return Proxy.newProxyInstance(
            MediaItemFormatInfo::class.java.classLoader,
            arrayOf(MediaItemFormatInfo::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getVideoId" -> videoId
                "isUnplayable" -> unplayable
                "containsDashFormats" -> hasDash
                "containsSabrFormats" -> hasSabr
                "containsDashUrl" -> hasDashUrl
                "containsHlsUrl" -> hasHlsUrl
                "containsUrlFormats" -> hasUrlFormats
                "getUrlFormats" -> if (hasUrlFormats) listOf<Any>() else null
                "isCacheActual" -> true
                "getVolumeLevel" -> 1.0f
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 1.0f
                    else -> null
                }
            }
        } as MediaItemFormatInfo
    }

    @Test
    fun selectFirstPlayable_skips360pUrlFormatsOnlyClient_andSelectsAdaptiveClient() {
        val tv360pOnly = fakeFormatInfo("vid1", unplayable = false, hasUrlFormats = true)
        val webAdaptive = fakeFormatInfo("vid1", unplayable = false, hasDash = true, hasUrlFormats = true)
        val clients = listOf(tv360pOnly, webAdaptive)

        val selected = FormatInfoWrapper.selectFirstPlayable { predicate ->
            clients.firstOrNull(predicate)
        }

        assertNotNull(selected)
        assertEquals(
            "Must skip 360p-only client and select adaptive client",
            true,
            selected?.containsDashFormats()
        )
    }

    @Test
    fun selectFirstPlayable_skips360pUrlFormatsOnlyClient_andSelectsSabrClient() {
        val tv360pOnly = fakeFormatInfo("vid1", unplayable = false, hasUrlFormats = true)
        val webSabr = fakeFormatInfo("vid1", unplayable = false, hasSabr = true, hasUrlFormats = true)
        val clients = listOf(tv360pOnly, webSabr)

        val selected = FormatInfoWrapper.selectFirstPlayable { predicate ->
            clients.firstOrNull(predicate)
        }

        assertNotNull(selected)
        assertEquals(
            "Must skip 360p-only client and select SABR client",
            true,
            selected?.containsSabrFormats()
        )
    }

    @Test
    fun selectFirstPlayable_fallsBackTo360pUrlFormats_whenNoClientHasAdaptiveFormats() {
        val tv360pOnly = fakeFormatInfo("vid2", unplayable = false, hasUrlFormats = true)
        val clients = listOf(tv360pOnly)

        val selected = FormatInfoWrapper.selectFirstPlayable { predicate ->
            clients.firstOrNull(predicate)
        }

        assertNotNull(selected)
        assertEquals(true, selected?.containsUrlFormats())
    }
}
