package local.youtubetv.player

import local.youtubetv.data.PlaybackSettings

/**
 * The settings panel the household opens with `Up` while a video plays.
 *
 * It changes the same things as the Source menu's playback panel, from the player, so the
 * household does not have to leave the video to change them. Every change is the Source's
 * own, exactly as on the Source menu, and is written to the Source's row.
 *
 * - Picture: from the next player page. The Activity builds a new page for the video that is
 *   playing when the panel closes, so the change is seen at once.
 * - Speed: at once.
 * - Skip the start and Skip the end: from the next video.
 * - Autoplay-next: at the end of this video.
 *
 * @property line which line the highlight is on.
 * @property playback the Source's playback settings, as the panel has changed them so far.
 * @property autoplayNext the Source's autoplay-next, as the panel has changed it so far.
 * @property openedWith the settings when the panel opened, so closing it can tell whether the
 *   picture changed.
 */
data class PlayerSettingsUi(
    val line: PlayerSettingsLine,
    val playback: PlaybackSettings,
    val autoplayNext: Boolean,
    val openedWith: PlaybackSettings,
) {
    /** `Up` or `Down`. It stops at both ends, like every list in this app. */
    fun moved(down: Boolean): PlayerSettingsUi {
        val lines = PlayerSettingsLine.entries
        val to = (if (down) line.ordinal + 1 else line.ordinal - 1).coerceIn(0, lines.size - 1)
        return copy(line = lines[to])
    }

    /** `Left` or `Right` on the highlighted line. */
    fun changed(right: Boolean): PlayerSettingsUi = when (line) {
        PlayerSettingsLine.PICTURE -> copy(playback = stepSourcePicture(playback, right))
        PlayerSettingsLine.SPEED -> copy(playback = playback.stepRate(right))
        PlayerSettingsLine.SKIP_START -> copy(playback = playback.stepSkipStart(right))
        PlayerSettingsLine.SKIP_END -> copy(playback = playback.stepSkipEnd(right))
        // On is to the right, like a switch.
        PlayerSettingsLine.AUTOPLAY_NEXT -> copy(autoplayNext = right)
    }

    /** True when closing the panel has to build a new page, because the picture cap moved. */
    val pictureChanged: Boolean get() = playback.qualityName != openedWith.qualityName

    companion object {
        fun open(playback: PlaybackSettings, autoplayNext: Boolean): PlayerSettingsUi =
            PlayerSettingsUi(PlayerSettingsLine.PICTURE, playback, autoplayNext, playback)
    }
}

/** The panel's lines, top to bottom. */
enum class PlayerSettingsLine { PICTURE, SPEED, SKIP_START, SKIP_END, AUTOPLAY_NEXT }

/** A Source's picture choices: the app's own setting first, then every cap. */
private val SOURCE_PICTURES: List<VideoQuality?> = listOf(null) + VideoQuality.entries

private fun sourcePicture(playback: PlaybackSettings): VideoQuality? =
    playback.qualityName?.let { name -> VideoQuality.entries.firstOrNull { it.name == name } }

private fun stepSourcePicture(playback: PlaybackSettings, right: Boolean): PlaybackSettings {
    val at = SOURCE_PICTURES.indexOf(sourcePicture(playback)).coerceAtLeast(0)
    val to = (if (right) at + 1 else at - 1).coerceIn(0, SOURCE_PICTURES.size - 1)
    return playback.copy(qualityName = SOURCE_PICTURES[to]?.name)
}

private fun arrowed(label: String, at: Int, count: Int): String {
    val left = if (at > 0) "‹ " else ""
    val right = if (at < count - 1) " ›" else ""
    return "$left$label$right"
}

/**
 * The panel's lines as they are drawn, each with the setting it is on and arrows where it can
 * still move.
 *
 * @param appQuality the app's own picture setting, which a Source without one of its own uses.
 */
fun playerSettingsLines(ui: PlayerSettingsUi, appQuality: VideoQuality): List<Pair<PlayerSettingsLine, String>> {
    val playback = ui.playback
    val picture = sourcePicture(playback)
    val pictureLabel = picture?.label ?: "App setting (${appQuality.label})"
    val rateAt = PlaybackSettings.RATES.indexOf(playback.rate).coerceAtLeast(0)
    val skipSteps = PlaybackSettings.SKIP_MAX_SECONDS / PlaybackSettings.SKIP_STEP_SECONDS + 1
    return listOf(
        PlayerSettingsLine.PICTURE to
            "Picture: ${arrowed(pictureLabel, SOURCE_PICTURES.indexOf(picture).coerceAtLeast(0), SOURCE_PICTURES.size)}",
        PlayerSettingsLine.SPEED to
            "Speed: ${arrowed(PlaybackSettings.rateLabel(playback.rate), rateAt, PlaybackSettings.RATES.size)}",
        PlayerSettingsLine.SKIP_START to
            "Skip the start: ${arrowed(PlaybackSettings.skipLabel(playback.skipStartSeconds), playback.skipStartSeconds / PlaybackSettings.SKIP_STEP_SECONDS, skipSteps)}",
        PlayerSettingsLine.SKIP_END to
            "Skip the end: ${arrowed(PlaybackSettings.skipLabel(playback.skipEndSeconds), playback.skipEndSeconds / PlaybackSettings.SKIP_STEP_SECONDS, skipSteps)}",
        PlayerSettingsLine.AUTOPLAY_NEXT to
            "Autoplay next: ${if (ui.autoplayNext) "‹ On" else "Off ›"}",
    )
}

/** The panel's title. */
const val PLAYER_SETTINGS_TITLE = "Playback for this Source"

/** The line under the title. */
const val PLAYER_SETTINGS_HINT = "Up and Down choose. Left and Right change. OK or BACK closes."

/**
 * What the player says it is showing, in the words the household knows: `720p`, not `hd720`.
 *
 * YouTube's names are the IFrame API's. An empty or unknown name is shown as `…`, because
 * the player has not said yet.
 */
fun shownQualityLabel(youtubeQuality: String): String = when (youtubeQuality) {
    "hd2160" -> "2160p"
    "hd1440" -> "1440p"
    "hd1080" -> "1080p"
    "hd720" -> "720p"
    "large" -> "480p"
    "medium" -> "360p"
    "small" -> "240p"
    "tiny" -> "144p"
    else -> "…"
}

/** The line that says what YouTube is sending now. The cap is a ceiling, not a choice. */
fun shownQualityLine(youtubeQuality: String): String = "Now showing: ${shownQualityLabel(youtubeQuality)}"
