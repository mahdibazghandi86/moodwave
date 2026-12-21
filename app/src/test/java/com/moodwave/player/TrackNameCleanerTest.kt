package com.moodwave.player

import com.moodwave.player.model.TrackNameCleaner
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackNameCleanerTest {

    @Test
    fun persianTitleWithSiteDomain() {
        assertEquals("آهنگ غمگین", TrackNameCleaner.clean("آهنگ غمگین - www.musicfa.ir"))
    }

    @Test
    fun englishDownloadPrefixAndDomainAndQuality() {
        assertEquals("New Song", TrackNameCleaner.clean("Download New Song 320 - site.com"))
    }

    @Test
    fun artistWithSiteDomain() {
        assertEquals("Artist", TrackNameCleaner.clean("Artist www.example.com"))
    }

    @Test
    fun normalTitleStaysUnchanged() {
        assertEquals("My Happy Song", TrackNameCleaner.clean("My Happy Song"))
        assertEquals("آهنگ غمگین", TrackNameCleaner.clean("آهنگ غمگین"))
        // A plain dash separator is removed too.
        assertEquals("Ebi Khaterat", TrackNameCleaner.clean("Ebi - Khaterat"))
    }

    @Test
    fun fullLinkIsRemoved() {
        assertEquals("My Song", TrackNameCleaner.clean("My Song https://downloads.example.ir/track/1"))
        assertEquals("My Song", TrackNameCleaner.clean("http://site.net/music My Song"))
    }

    @Test
    fun domainWithPathIsRemoved() {
        assertEquals("My Song", TrackNameCleaner.clean("My Song - site.net/music/pop"))
        assertEquals("My Song", TrackNameCleaner.clean("example.ir My Song"))
    }

    @Test
    fun bracketedSiteAddressIsRemoved() {
        assertEquals("My Song", TrackNameCleaner.clean("My Song (www.site.com)"))
        assertEquals("My Song", TrackNameCleaner.clean("My Song [https://site.ir]"))
    }

    @Test
    fun persianDownloadWordsAreRemoved() {
        assertEquals("آهنگ غمگین", TrackNameCleaner.clean("دانلود آهنگ آهنگ غمگین"))
        assertEquals("آهنگ غمگین", TrackNameCleaner.clean("آهنگ غمگین - دانلود آهنگ"))
        assertEquals("آهنگ غمگین", TrackNameCleaner.clean("آهنگ غمگین آهنگ جدید"))
    }

    @Test
    fun extraSeparatorsAndSpacesAreCleaned() {
        assertEquals("My Song", TrackNameCleaner.clean("__My Song__"))
        assertEquals("My Song", TrackNameCleaner.clean("My Song | site.com"))
        assertEquals("My Song", TrackNameCleaner.clean("My  Song:"))
    }

    @Test
    fun wordThatOnlyLooksLikeSitePartStays() {
        // ".in" without a domain name is not a domain.
        assertEquals("Rock in Athens", TrackNameCleaner.clean("Rock in Athens"))
        // A word containing download inside a longer word stays.
        assertEquals("Downloadeder Song", TrackNameCleaner.clean("Downloadeder Song"))
    }

    @Test
    fun emptyResultFallsBackToOriginal() {
        assertEquals("www.site.com", TrackNameCleaner.clean("www.site.com"))
        assertEquals("Download", TrackNameCleaner.clean("Download"))
        assertEquals("", TrackNameCleaner.clean("   "))
    }

    @Test
    fun knownSiteNamesAreRemoved() {
        assertEquals("My Song", TrackNameCleaner.clean("My Song - musicfa"))
        assertEquals("آهنگ غمگین", TrackNameCleaner.clean("آهنگ غمگین - موزیکفا"))
    }
}
