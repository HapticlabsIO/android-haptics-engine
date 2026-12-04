package io.hapticlabs.engine

import androidx.test.platform.app.InstrumentationRegistry

/**
 * @return The bytes of a file in the test assets. The .test files there are [TestFormat] files
 * linking test.mp4 next to them
 */
fun testAsset(name: String): ByteArray =
    InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }

/**
 * Haptics that [TestFormat] files play.
 */
enum class TestHaptics(val content: HapticContent) {
    /** Holds 4096 for 8192 ms, while fading from 100 Hz to 215.2 Hz */
    SINE_FADE(
        HapticContent(listOf(Layer(listOf(Segment(393216, 4096, 0, false)), listOf(Segment(393216, 10000, 21520, true)))))
    ),

    /** Vibrates for 100 ms, while its frequency lasts 500 ms */
    VIBRATION_SHORTER_THAN_ITS_FREQUENCY(
        HapticContent(listOf(Layer(listOf(Segment(4800, 32768, 0, false)), listOf(Segment(24000, 15000, 15000, false)))))
    ),

    /** 100 ms of vibration, a click of one period, 320 48000ths of a second, and another 100 ms of vibration, at 150 Hz */
    CLICK_BETWEEN_VIBRATIONS(
        HapticContent(
            listOf(
                Layer(
                    listOf(Segment(4800, 32768, 0, false), Segment(320, 0, 32768, false), Segment(4800, 32768, 0, false)),
                    listOf(Segment(9920, 15000, 15000, false))
                )
            ),
            listOf(HapticPulse(4800, 1f, 150f))
        )
    ),

    /** Vibrates for 100 ms and then holds that amplitude forever */
    ENDS_ON_AN_AMPLITUDE(
        HapticContent(listOf(Layer(listOf(Segment(4800, 32768, 32768, false)), listOf(Segment(4800, 15000, 15000, false)))))
    )
}

/**
 * @return A [TestFormat] file playing [haptics] together, linking [link] if it isn't null
 */
fun testFileOf(vararg haptics: TestHaptics, link: String? = null): ByteArray =
    (listOfNotNull(link?.let { "$LINK_PREFIX$it" }) + haptics.map { it.name }).joinToString("\n").toByteArray()

private const val LINK_PREFIX = "link "

/**
 * Haptic files for tests, in text: each line names [TestHaptics], all of which play together, or
 * is `link ` followed by a link to media.
 */
object TestFormat : HapticFormat {
    override val name = "test"

    override fun decode(source: HapticSource): HapticContent {
        val (links, names) = source.bytes.toString(Charsets.UTF_8).lines().filter { it.isNotBlank() }
            .partition { it.startsWith(LINK_PREFIX) }
        val contents = names.map { TestHaptics.valueOf(it).content }
        return HapticContent(
            contents.flatMap { it.layers },
            contents.flatMap { it.pulses },
            contents.flatMap { it.deviceEffects },
            links.map { MediaClip(it.removePrefix(LINK_PREFIX)) }
        )
    }
}
