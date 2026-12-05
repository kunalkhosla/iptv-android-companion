package com.khouch.core.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlesTest {
    @Test fun parsesBasicCuesWithHours() {
        val vtt = "WEBVTT\n\n1\n00:00:01.000 --> 00:00:03.500\nHello\n\n2\n01:02:03.040 --> 01:02:05.000\nWorld\n"
        val cues = WebVtt.parse(vtt)
        assertEquals(2, cues.size)
        assertEquals(SubtitleCue(1000, 3500, "Hello"), cues[0])
        assertEquals(3_723_040L, cues[1].startMs)
        assertEquals(3_725_000L, cues[1].endMs)
    }

    @Test fun hoursOptionalAndCommaAndShortFraction() {
        val cues = WebVtt.parse("WEBVTT\n\n01:02.5 --> 01:04,25\nHi\n")
        assertEquals(62_500L, cues[0].startMs)
        assertEquals(64_250L, cues[0].endMs)
    }

    @Test fun cueSettingsIgnoredAndTagsStripped() {
        val cues = WebVtt.parse("WEBVTT\n\n00:01.000 --> 00:02.000 align:start position:10%\n<i>Hi</i> <c.yellow>there</c> &amp; {\\an8}you\n")
        assertEquals("Hi there & you", cues[0].text)
        assertEquals(2000L, cues[0].endMs)
    }

    @Test fun multiLineKeptAndBlankLinesSplit() {
        val cues = WebVtt.parse("WEBVTT\r\n\r\n00:01.000 --> 00:02.000\r\nline one\r\nline two\r\n\r\n00:03.000 --> 00:04.000\r\nnext\r\n")
        assertEquals(2, cues.size)
        assertEquals("line one\nline two", cues[0].text)
    }

    @Test fun skipsNoteStyleBomAndBadCues() {
        val vtt = "﻿WEBVTT\n\nNOTE a --> b comment\n\nSTYLE\n::cue { color: red }\n\n00:05.000 --> 00:04.000\nbackwards\n\n00:01.000 --> 00:02.000\n<b></b>\n\n00:06.000 --> 00:07.000\nok\n"
        val cues = WebVtt.parse(vtt)
        // NOTE with an arrow has unparseable timing and is dropped; backwards/empty dropped.
        assertEquals(listOf("ok"), cues.map { it.text })
    }

    @Test fun sortsByStart() {
        val cues = WebVtt.parse("WEBVTT\n\n00:10.000 --> 00:11.000\nb\n\n00:01.000 --> 00:02.000\na\n")
        assertEquals(listOf("a", "b"), cues.map { it.text })
    }

    @Test fun cueLookup() {
        val cues = WebVtt.parse("WEBVTT\n\n00:01.000 --> 00:03.000\na\n\n00:05.000 --> 00:06.000\nb\n")
        assertNull(SubtitleCues.activeText(cues, 500))
        assertEquals("a", SubtitleCues.activeText(cues, 1000))
        assertEquals("a", SubtitleCues.activeText(cues, 2999))
        assertNull(SubtitleCues.activeText(cues, 3000))
        assertNull(SubtitleCues.activeText(cues, 4000))
        assertEquals("b", SubtitleCues.activeText(cues, 5500))
        assertNull(SubtitleCues.activeText(cues, 9000))
        assertNull(SubtitleCues.activeText(emptyList(), 1))
    }

    @Test fun cueLookupOverlapAndOffset() {
        val cues = listOf(SubtitleCue(0, 10_000, "long"), SubtitleCue(2000, 3000, "short"))
        assertEquals("long\nshort", SubtitleCues.activeText(cues, 2500))
        assertEquals("long", SubtitleCues.activeText(cues, 5000))
        // offset +1000: subtitles shown 1 s later
        assertNull(SubtitleCues.activeText(listOf(SubtitleCue(1000, 2000, "x")), 1500, 1000))
        assertEquals("x", SubtitleCues.activeText(listOf(SubtitleCue(1000, 2000, "x")), 2500, 1000))
        // negative offset shows earlier
        assertEquals("x", SubtitleCues.activeText(listOf(SubtitleCue(1000, 2000, "x")), 600, -500))
    }

    @Test fun entitiesAndLiteralLessThan() {
        val cues = WebVtt.parse("WEBVTT\n\n00:01.000 --> 00:02.000\nHe said &quot;hi&quot; &#39;x&#39; &#x41; 3 < 5 &amp; <i>ok</i>\n")
        assertEquals("He said \"hi\" 'x' A 3 < 5 & ok", cues[0].text)
    }

    @Test fun longOverlappingCueStillFound() {
        val cues = ArrayList<SubtitleCue>()
        cues.add(SubtitleCue(0, 100_000, "long"))
        for (i in 1..10) cues.add(SubtitleCue(i * 1000L, i * 1000L + 500, "s$i"))
        assertEquals("long", SubtitleCues.activeText(cues, 50_000))
    }

    @Test fun timeoutMessage() {
        assertEquals("Still fetching, try again in a moment", SubtitleMessages.forResult(SubtitleResult.Timeout))
    }

    @Test fun httpClassification() {
        assertEquals(SubtitleResult.NotFound, SubtitleHttp.classify(404, null))
        assertEquals(SubtitleResult.Busy(7), SubtitleHttp.classify(503, "7"))
        assertEquals(SubtitleResult.Busy(SubtitleHttp.DEFAULT_RETRY_SECS), SubtitleHttp.classify(503, null))
        assertEquals(SubtitleResult.Busy(120), SubtitleHttp.classify(503, "9999"))
        assertEquals(SubtitleResult.Unauthorized, SubtitleHttp.classify(401, null))
        assertEquals(SubtitleResult.Failed(500), SubtitleHttp.classify(500, null))
        assertEquals("No subtitles found", SubtitleMessages.forResult(SubtitleResult.NotFound))
        assertTrue(SubtitleMessages.forResult(SubtitleResult.Busy(5))!!.contains("5 s"))
        assertNull(SubtitleMessages.forResult(SubtitleResult.Ok(emptyList())))
    }
}
