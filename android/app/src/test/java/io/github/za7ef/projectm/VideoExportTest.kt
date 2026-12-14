// Copyright © 2026 za7ef
package io.github.za7ef.projectm

import io.github.za7ef.projectm.ui.VideoExport
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoExportTest {
    @Test fun outputSizeKeepsSmallVideos() = assertEquals(1280 to 720, VideoExport.outputSize(1280, 720))
    @Test fun outputSizeCapsLongSideAndStaysEven() {
        assertEquals(1080 to 1920, VideoExport.outputSize(2160, 3840))
        val (w, h) = VideoExport.outputSize(1081, 2401)
        assertEquals(0, w % 2); assertEquals(0, h % 2); assertEquals(1920, h)
    }
    @Test fun identityLutIsIdentity() {
        val id = floatArrayOf(1f,0f,0f,0f,0f, 0f,1f,0f,0f,0f, 0f,0f,1f,0f,0f, 0f,0f,0f,1f,0f)
        val c = VideoExport.lutCube(id)
        assertEquals(33, c.size)
        assertEquals(0xFF000000.toInt(), c[0][0][0])
        assertEquals(0xFFFFFFFF.toInt(), c[32][32][32])
        assertEquals(0xFFFF0000.toInt(), c[32][0][0])
        assertEquals(0xFF0000FF.toInt(), c[0][0][32])
    }
    @Test fun lutClamps() {
        val boost = floatArrayOf(2f,0f,0f,0f,0f, 0f,2f,0f,0f,0f, 0f,0f,2f,0f,0f, 0f,0f,0f,1f,0f)
        assertEquals(0xFFFFFFFF.toInt(), VideoExport.lutCube(boost)[20][20][20])
    }
}
