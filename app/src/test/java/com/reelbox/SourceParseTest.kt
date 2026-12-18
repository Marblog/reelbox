package com.reelbox

import com.reelbox.source.Http
import com.reelbox.source.MacCmsSource
import com.reelbox.source.XVideosSource
import okhttp3.Headers
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class SourceParseTest {
    @Test fun xvideosListParsing() {
        val html = """<div class="thumb-block"><div class="thumb"><a href="/video.abc/x"><img data-src="https://c.example/t.jpg"/></a></div>
            <div class="thumb-under"><p class="title"><a href="/video.abc/x" title="Title One">Title One</a></p></div></div>
            <div class="thumb-block"><p class="title"></p></div>"""
        val r = XVideosSource().parse("https://www.xvideos.com", html)
        assertEquals(1, r.size)
        assertEquals("Title One", r[0].title)
        assertEquals("https://www.xvideos.com/video.abc/x", r[0].pageUrl)
        assertEquals("https://c.example/t.jpg", r[0].cover)
    }

    @Test fun xvideosPlayUrlPrefersHls() {
        val html = "html5player.setVideoUrlHigh('https://h/a.mp4');html5player.setVideoHLS('https://h/a.m3u8');"
        assertEquals("https://h/a.m3u8", XVideosSource().extractPlayUrl(html))
        assertEquals("https://h/a.mp4", XVideosSource().extractPlayUrl("html5player.setVideoUrlHigh('https://h/a.mp4');"))
    }

    @Test(expected = IllegalStateException::class) fun xvideosPlayUrlMissing() { XVideosSource().extractPlayUrl("<html/>") }

    @Test fun maccmsPicksM3u8() {
        val raw = "第1集${"$"}http://a/1.mp4#第2集${"$"}http://a/2.m3u8${"$"}${"$"}${"$"}线路2${"$"}http://b/c.m3u8"
        assertEquals("http://a/2.m3u8", MacCmsSource().pickUrl(raw))
        assertNull(MacCmsSource().pickUrl(""))
    }

    @Test fun challengeDetection() {
        assertTrue(Http.isChallenge(403, Headers.headersOf("cf-mitigated", "challenge"), ""))
        assertTrue(Http.isChallenge(503, Headers.headersOf(), "<title>Just a moment...</title>"))
        assertFalse(Http.isChallenge(200, Headers.headersOf(), "Just a moment"))
        assertFalse(Http.isChallenge(404, Headers.headersOf(), "not found"))
    }

    @Test fun hlsKeyAndAesDecrypt() {
        val base = URI("https://cdn.example/v/index.m3u8")
        val k1 = parseHlsKey("""#EXT-X-KEY:METHOD=AES-128,URI="enc.key",IV=0x00000000000000000000000000000005""", base)
        assertNotNull(k1)
        assertEquals("https://cdn.example/v/enc.key", k1!!.uri)
        assertEquals("00000000000000000000000000000005", k1.ivHex)
        assertNull(parseHlsKey("#EXT-X-KEY:METHOD=NONE", base))

        val key = ByteArray(16) { (it + 1).toByte() }
        val iv = buildIv(null, 7L)
        assertEquals(7, iv[15].toInt())
        val plain = "hello hls segment".encodeToByteArray()
        val enc = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }.doFinal(plain)
        assertArrayEquals(plain, decryptAes128(enc, key, iv))
    }
}
