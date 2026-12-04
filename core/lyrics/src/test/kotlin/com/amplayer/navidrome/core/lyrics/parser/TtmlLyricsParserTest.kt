package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.VoiceAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtmlLyricsParserTest {

    private val parser = TtmlLyricsParser()
    private val context = LyricsParseContext(
        songId = "song-ttml-1",
        serverId = ServerId("srv-1"),
        source = LyricsSource.AMLL_TTML_DB,
        displayTitle = "Duet Song",
        displayArtist = "Artist A & Artist B",
        injectInterludes = false,
    )

    @Test
    fun parsesAppleMusicTtmlWithSyllablesDuetBackgroundAndBilingualTracks() {
        val ttml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal"
                xml:lang="en">
              <head>
                <metadata>
                  <ttm:agent type="person" xml:id="v1"/>
                  <ttm:agent type="person" xml:id="v2"/>
                  <ttm:agent type="group" xml:id="v1000"/>
                  <iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal">
                    <translations>
                      <translation xml:lang="zh-Hans">
                        <text for="L1">你好世界</text>
                      </translation>
                    </translations>
                    <transliterations>
                      <transliteration xml:lang="en-Latn">
                        <text for="L1">he-lo wurld</text>
                      </transliteration>
                    </transliterations>
                  </iTunesMetadata>
                </metadata>
              </head>
              <body>
                <div>
                  <p begin="00:05.000" end="00:08.500" ttm:agent="v1" itunes:key="L1">
                    <span begin="00:05.000" end="00:05.500">Hel</span><span begin="00:05.500" end="00:06.100">lo</span> <span begin="00:06.200" end="00:07.400">world</span>
                    <span ttm:role="x-bg"><span begin="00:07.500" end="00:08.000">(yeah</span> <span begin="00:08.000" end="00:08.400">world)</span></span>
                  </p>
                  <p begin="00:10.000" end="00:13.000" ttm:agent="v2">
                    <span begin="00:10.000" end="00:11.200">Shine</span> <span begin="00:11.200" end="00:12.800">bright</span>
                    <span ttm:role="x-translation" xml:lang="zh-Hans">耀眼闪亮</span>
                    <span ttm:role="x-roman">shain brait</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        assertTrue(parser.canParse(ttml))
        val track = parser.parse(ttml, context)
        assertNotNull(track)
        track!!

        assertTrue(track.isSynced)
        assertTrue(track.isWordByWord)
        assertTrue(track.hasDuet)
        assertTrue(track.hasTranslation)
        assertTrue(track.hasRomanization)
        assertEquals("en", track.language)
        assertEquals(2, track.lines.size)

        val line1 = track.lines[0]
        assertEquals(VoiceAgent.PRIMARY, line1.voiceAgent)
        assertEquals(5_000L, line1.startTimeMs)
        assertEquals(8_500L, line1.endTimeMs)
        assertEquals("Hello world", line1.text)
        assertEquals("你好世界", line1.translation)
        assertEquals("he-lo wurld", line1.romanization)
        assertEquals(3, line1.words.size)
        assertFalse(line1.words[0].isTrailingSpace)
        assertTrue(line1.words[1].isTrailingSpace)
        assertEquals("world", line1.words[2].text)

        assertEquals(1, line1.backgroundLines.size)
        val bg = line1.backgroundLines[0]
        assertEquals(VoiceAgent.BACKGROUND, bg.voiceAgent)
        assertEquals("yeah world", bg.text)
        assertEquals(2, bg.words.size)

        val line2 = track.lines[1]
        assertEquals(VoiceAgent.SECONDARY, line2.voiceAgent)
        assertEquals("Shine bright", line2.text)
        assertEquals("耀眼闪亮", line2.translation)
        assertEquals("shain brait", line2.romanization)
    }

    @Test
    fun selectsBestBcp47TranslationAcrossMetadataAndInlineTracks() {
        val ttml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal"
                xml:lang="ja">
              <head>
                <metadata>
                  <iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal">
                    <translations>
                      <translation xml:lang="en">
                        <text for="L1">English translation</text>
                      </translation>
                      <translation xml:lang="zh-TW">
                        <text for="L1">繁體中文翻譯</text>
                      </translation>
                      <translation xml:lang="zh-CN">
                        <text for="L1">简体中文翻译</text>
                      </translation>
                    </translations>
                  </iTunesMetadata>
                </metadata>
              </head>
              <body>
                <div>
                  <p begin="00:01.000" end="00:04.000" itunes:key="L1">
                    <span begin="00:01.000" end="00:04.000">ありがとう</span>
                  </p>
                  <p begin="00:05.000" end="00:08.000">
                    <span begin="00:05.000" end="00:08.000">さよなら</span>
                    <span ttm:role="x-translation" xml:lang="zh-Hans">再见（简）</span>
                    <span ttm:role="x-translation" xml:lang="zh-Hant">再見（繁）</span>
                    <span ttm:role="x-translation" xml:lang="en">Goodbye</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val hansTrack = parser.parse(ttml, context.copy(preferredTranslationLanguage = "zh-Hans"))
        assertNotNull(hansTrack)
        assertEquals("简体中文翻译", hansTrack!!.lines[0].translation)
        assertEquals("再见（简）", hansTrack.lines[1].translation)

        val hantTrack = parser.parse(ttml, context.copy(preferredTranslationLanguage = "zh-Hant-TW"))
        assertNotNull(hantTrack)
        assertEquals("繁體中文翻譯", hantTrack!!.lines[0].translation)
        assertEquals("再見（繁）", hantTrack.lines[1].translation)

        val enTrack = parser.parse(ttml, context.copy(preferredTranslationLanguage = "en-US"))
        assertNotNull(enTrack)
        assertEquals("English translation", enTrack!!.lines[0].translation)
        assertEquals("Goodbye", enTrack.lines[1].translation)
    }

    @Test
    fun malformedXmlReturnsNullWithoutThrowing() {
        assertFalse(parser.canParse("[00:10.00]Plain LRC line"))
        assertNull(parser.parse("<tt><body><p>unclosed", context))
    }
}
