package local.youtubetv.player

import local.youtubetv.data.PlaybackSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSettingsTest {

    private val opened = PlayerSettingsUi.open(PlaybackSettings.DEFAULT, autoplayNext = true)

    @Test
    fun `Up and Down move between the lines and stop at both ends`() {
        assertEquals(PlayerSettingsLine.PICTURE, opened.moved(down = false).line)
        assertEquals(PlayerSettingsLine.SPEED, opened.moved(down = true).line)
        var at = opened
        repeat(10) { at = at.moved(down = true) }
        assertEquals(PlayerSettingsLine.AUTOPLAY_NEXT, at.line)
    }

    @Test
    fun `Right on the picture line moves from the app setting to 1080p and marks a change`() {
        val changed = opened.changed(right = true)
        assertEquals(VideoQuality.AUTO.name, changed.playback.qualityName)
        assertEquals(VideoQuality.P1080.name, changed.changed(right = true).playback.qualityName)
        assertTrue(changed.pictureChanged)
        assertFalse(opened.pictureChanged)
    }

    @Test
    fun `Right on the speed line goes up one step`() {
        val speed = opened.moved(down = true).changed(right = true)
        assertEquals(1.25f, speed.playback.rate)
        assertFalse(speed.pictureChanged)
    }

    @Test
    fun `autoplay is on to the right and off to the left`() {
        var at = opened
        repeat(4) { at = at.moved(down = true) }
        assertFalse(at.changed(right = false).autoplayNext)
        assertTrue(at.changed(right = false).changed(right = true).autoplayNext)
    }

    @Test
    fun `the lines say the setting and where it can move`() {
        val lines = playerSettingsLines(opened, VideoQuality.P720).toMap()
        assertEquals("Picture: App setting (720p) ›", lines[PlayerSettingsLine.PICTURE])
        assertEquals("Speed: ‹ 1× ›", lines[PlayerSettingsLine.SPEED])
        assertEquals("Skip the start: Off ›", lines[PlayerSettingsLine.SKIP_START])
        assertEquals("Autoplay next: ‹ On", lines[PlayerSettingsLine.AUTOPLAY_NEXT])
    }

    @Test
    fun `YouTube's quality names read as picture heights`() {
        assertEquals("Now showing: 360p", shownQualityLine("medium"))
        assertEquals("Now showing: 1080p", shownQualityLine("hd1080"))
        assertEquals("Now showing: …", shownQualityLine(""))
    }
}
