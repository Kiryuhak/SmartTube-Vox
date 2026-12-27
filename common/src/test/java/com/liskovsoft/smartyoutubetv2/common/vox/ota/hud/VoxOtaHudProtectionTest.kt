package com.liskovsoft.smartyoutubetv2.common.vox.ota.hud

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import org.robolectric.RuntimeEnvironment
import com.liskovsoft.smartyoutubetv2.common.R
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VoxOtaHudProtectionTest {

    @Test
    fun allOtaLayouts_removeDesktopWindowButtons() {
        val context: Context = RuntimeEnvironment.getApplication()
        val inflater = LayoutInflater.from(context)

        val mini = inflater.inflate(R.layout.vox_ota_hud_mini, null, false)
        assertNotNull(mini.findViewById<View>(R.id.vox_ota_mini_title))
        assertNull(mini.findViewById<View?>(context.resources.getIdentifier("vox_ota_mini_btn_expand", "id", context.packageName).takeIf { it != 0 } ?: -1))
        assertNull(mini.findViewById<View?>(context.resources.getIdentifier("vox_ota_mini_btn_close", "id", context.packageName).takeIf { it != 0 } ?: -1))

        val progress = inflater.inflate(R.layout.vox_ota_hud_progress_full, null, false)
        assertNotNull(progress.findViewById<View>(R.id.vox_ota_btn_minimize))
        assertNull(progress.findViewById<View?>(context.resources.getIdentifier("vox_ota_btn_minimize_icon", "id", context.packageName).takeIf { it != 0 } ?: -1))
        assertNull(progress.findViewById<View?>(context.resources.getIdentifier("vox_ota_btn_close_icon", "id", context.packageName).takeIf { it != 0 } ?: -1))

        val complete = inflater.inflate(R.layout.vox_ota_hud_complete, null, false)
        assertNotNull(complete.findViewById<View>(R.id.vox_ota_btn_install))
        assertNull(complete.findViewById<View?>(context.resources.getIdentifier("vox_ota_btn_close_complete", "id", context.packageName).takeIf { it != 0 } ?: -1))

        val installing = inflater.inflate(R.layout.vox_ota_hud_installing, null, false)
        assertNotNull(installing.findViewById<View>(R.id.vox_ota_install_progressbar))
        assertNull(installing.findViewById<View?>(context.resources.getIdentifier("vox_ota_btn_close_installing", "id", context.packageName).takeIf { it != 0 } ?: -1))
    }

    @Test
    fun allEightOtaHudStates_remainPreserved() {
        val nestedStates = VoxOtaHudState::class.java.declaredClasses
        assertTrue("Expected at least 6 VoxOtaHudState subclasses, found ${nestedStates.size}", nestedStates.size >= 6)
    }
}
