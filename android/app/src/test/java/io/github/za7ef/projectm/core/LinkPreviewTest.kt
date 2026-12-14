// Copyright © 2026 za7ef
package io.github.za7ef.projectm.core

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class LinkPreviewTest {
    @Test fun firstUrl() {
        assertEquals("https://example.com/a?b=1", LinkPreview.firstUrl("شوف https://example.com/a?b=1، حلو"))
        assertNull(LinkPreview.firstUrl("http://example.com only https is fetched"))
        assertEquals(2, LinkPreview.urls("a https://x.com/1. b http://y.org").size)
    }
    @Test fun youtube() {
        assertEquals("dQw4w9WgXcQ", LinkPreview.youtubeId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=1"))
        assertEquals("dQw4w9WgXcQ", LinkPreview.youtubeId("https://youtu.be/dQw4w9WgXcQ?si=x"))
        assertEquals("abcDEF12345", LinkPreview.youtubeId("https://m.youtube.com/shorts/abcDEF12345"))
        assertNull(LinkPreview.youtubeId("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(253, LinkPreview.isoDuration("PT4M13S")); assertEquals(3723, LinkPreview.isoDuration("PT1H2M3S"))
    }
    @Test fun meta() {
        val m = LinkPreview.metaTags("""<head><meta property="og:title" content="A &amp; B"><meta content='d' name=description><title>x</title></head>""")
        assertEquals("A & B", m["og:title"]); assertEquals("d", m["description"])
    }
    @Test fun privateAddresses() {
        for (ip in listOf("127.0.0.1", "10.1.2.3", "192.168.1.1", "172.16.0.1", "169.254.1.1", "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "::ffff:10.0.0.1"))
            assertFalse(ip, LinkPreview.isPublic(InetAddress.getByName(ip)))
        assertTrue(LinkPreview.isPublic(InetAddress.getByName("8.8.8.8")))
        assertFalse(LinkPreview.isPublicHost("localhost"))
    }
}
