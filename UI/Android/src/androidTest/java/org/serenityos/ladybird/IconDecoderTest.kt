/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IconDecoderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun png(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun assertDecodes(width: Int, height: Int, expectedWidth: Int, expectedHeight: Int) {
        val icon = IconDecoder.decode(context, png(width, height), WebApps.ICON_SIZE)
        assertNotNull("$width x $height", icon)
        assertEquals(expectedWidth, icon!!.width)
        assertEquals(expectedHeight, icon.height)
        assertEquals(Color.RED, icon.getPixel(expectedWidth / 2, expectedHeight / 2))
    }

    @Test
    fun decodesIcons() {
        assertDecodes(192, 192, 192, 192)
        assertDecodes(864, 432, 432, 216)
    }

    @Test
    fun scalesLongIconsDown() = assertDecodes(8640, 100, 432, 5)

    @Test
    fun refusesWhatIsNoImage() {
        assertNull(IconDecoder.decode(context, "no image".toByteArray(), WebApps.ICON_SIZE))
        assertNull(IconDecoder.decode(context, ByteArray(0), WebApps.ICON_SIZE))
    }

    @Test
    fun isIsolated() {
        val service = context.packageManager.getServiceInfo(ComponentName(context, IconDecoder::class.java), PackageManager.GET_META_DATA)
        assertTrue(service.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0)
    }
}
