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
    /** Holds 0.0625 for 8192 ms, while its frequency fades from 0.25 to 0.75 */
    SINE_FADE(
        HapticContent(listOf(Layer(listOf(Segment(8192, 0.0625f, 0f, false)), listOf(Segment(8192, 0.25f, 0.75f, true)))))
    ),

    /** Vibrates for 100 ms, while its frequency lasts 500 ms */
    VIBRATION_SHORTER_THAN_ITS_FREQUENCY(
        HapticContent(listOf(Layer(listOf(Segment(100, 0.5f, 0f, false)), listOf(Segment(500, 0.5f, 0.5f, false)))))
    ),

    /** 100 ms of vibration, a click of one period, 8 ms, and another 100 ms of vibration */
    CLICK_BETWEEN_VIBRATIONS(
        HapticContent(
            listOf(
                Layer(
                    listOf(Segment(100, 0.5f, 0f, false), Segment(8, 0f, 0.5f, false), Segment(100, 0.5f, 0f, false)),
                    listOf(Segment(208, 0.5f, 0.5f, false))
                )
            ),
            listOf(HapticPulse(100, 1f, 0.3f))
        )
    ),

    /** Like [CLICK_BETWEEN_VIBRATIONS], with vibrations of 300 ms, which outlast what the click leaves ringing */
    CLICK_BETWEEN_LONG_VIBRATIONS(
        HapticContent(
            listOf(
                Layer(
                    listOf(Segment(300, 0.5f, 0f, false), Segment(8, 0f, 0.5f, false), Segment(300, 0.5f, 0f, false)),
                    listOf(Segment(608, 0.5f, 0.5f, false))
                )
            ),
            listOf(HapticPulse(300, 1f, 0.3f))
        )
    ),

    /** Holds an amplitude of 0.25 for 600 ms: weak, so that pulses stand out */
    WEAK_VIBRATION(
        HapticContent(listOf(Layer(listOf(Segment(600, 0.25f, 0f, false)), listOf(Segment(600, 0.5f, 0.5f, false)))))
    ),

    /** A pulse 300 ms in that plays as a click */
    CLICK_AT_300(HapticContent(emptyList(), listOf(HapticPulse(300, 1f, 0.5f)))),

    /** A pulse 300 ms in that plays as a tick */
    TICK_AT_300(HapticContent(emptyList(), listOf(HapticPulse(300, 1f, 1f)))),

    /** A pulse 300 ms in that plays as a low tick */
    LOW_TICK_AT_300(HapticContent(emptyList(), listOf(HapticPulse(300, 1f, 0f)))),

    /** Vibrates for 11 s, longer than an effect of the OS's haptics engine lasts */
    LONG_VIBRATION(
        HapticContent(listOf(Layer(listOf(Segment(11000, 0.5f, 0f, false)), listOf(Segment(11000, 0.5f, 0.5f, false)))))
    ),

    /**
     * Vibrates for 10 s, at an amplitude that alternates every 20 ms: in more ramps than
     * an effect of the OS's haptics engine holds
     */
    BUSY_VIBRATION(HapticContent(listOf(Layer(alternatingAmplitude(stepCount = 500), listOf(Segment(10000, 0.5f, 0.5f, false)))))),

    /** Vibrates for 100 ms and then holds that amplitude forever */
    ENDS_ON_AN_AMPLITUDE(
        HapticContent(listOf(Layer(listOf(Segment(100, 0.5f, 0.5f, false)), listOf(Segment(100, 0.5f, 0.5f, false)))))
    )
}

/** @return An amplitude that alternates between half and a quarter of full scale every 20 ms, [stepCount] times */
private fun alternatingAmplitude(stepCount: Int): List<Segment> {
    val amplitudeOf = { step: Int -> if (step == stepCount) 0f else if (step % 2 == 0) 0.5f else 0.25f }
    return List(stepCount) { Segment(20, amplitudeOf(it), amplitudeOf(it + 1), false) }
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
