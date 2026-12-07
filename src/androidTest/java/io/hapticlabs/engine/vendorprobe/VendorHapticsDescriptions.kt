package io.hapticlabs.engine.vendorprobe

import io.hapticlabs.hapticlabsplayer.core.VendorHaptics
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier

/**
 * The classes of vendor haptics engines that are known of: the standard's, which [VendorHaptics]
 * plays with, Xiaomi's older ones, and those of RichTap's own interface.
 */
internal val KNOWN_VENDOR_CLASSES = listOf(
    VendorHaptics.DYNAMIC_EFFECT,
    VendorHaptics.HAPTIC_PLAYER,
    "miui.os.DynamicEffect",
    "miui.os.HapticPlayer",
    "android.os.RichTapVibrationEffect",
    "richtap.os.PhonyVibrationEffect"
)

/** @return What the engine tells about itself, line by line */
internal fun VendorHaptics.describe(): List<String> = listOf("isAvailable", "getVersion").map { name ->
    "${VendorHaptics.HAPTIC_PLAYER}.$name(): ${outcomeOf { hapticPlayer.getMethod(name).invoke(null) }}"
}

/** @return What [effect] tells about what the engine parsed */
internal fun VendorHaptics.describeEffect(effect: VendorHaptics.Effect): String = listOf(
    "$effect",
    "getDuration(): ${outcomeOf { dynamicEffect.getMethod("getDuration").invoke(effect.instance) }}",
    "encapsulate(): ${outcomeOf { dynamicEffect.getMethod("encapsulate").invoke(effect.instance) }}"
).joinToString()

/** @return What reflection tells an app about the class called [name], line by line */
internal fun describeClass(name: String): List<String> {
    val type = try {
        Class.forName(name)
    } catch (_: ClassNotFoundException) {
        return listOf("$name: absent")
    } catch (e: LinkageError) {
        return listOf("$name: ${throwableTextOf(e)}")
    }
    val header = "$name: extends ${type.superclass?.name}, implements ${type.interfaces.map { it.name }}"
    return try {
        listOf(header) + membersOf(type).map { "  $it" }
    } catch (e: LinkageError) {
        // Members whose types the app can't load
        listOf(header, "  members: threw ${throwableTextOf(e)}")
    }
}

private fun membersOf(type: Class<*>): List<String> {
    val constructors = type.constructors.map { it.toGenericString() }
    val methods = type.methods.filter { it.declaringClass == type }.map { it.toGenericString() }.sorted()
    val constants = type.fields
        .filter { it.declaringClass == type && Modifier.isStatic(it.modifiers) }
        .map { "${it.name} = ${outcomeOf { it.get(null) }}" }
    // Hidden members are left out of these too, so they tell what else an app may reach
    val notPublic = outcomeOf {
        (type.declaredMethods.filterNot { Modifier.isPublic(it.modifiers) }.map { "${it.name}()" } +
            type.declaredFields.filterNot { Modifier.isPublic(it.modifiers) }.map { it.name }).distinct().sorted()
    }
    return constructors + methods + constants + "not public: $notPublic"
}

/** @return What [probe] returns as text, or what it throws, as probing is about finding out which */
internal fun outcomeOf(probe: () -> Any?): String =
    try {
        valueTextOf(probe())
    } catch (e: Exception) {
        "threw ${throwableTextOf(e)}"
    } catch (e: LinkageError) {
        "threw ${throwableTextOf(e)}"
    }

private fun valueTextOf(value: Any?): String = when (value) {
    Unit -> "ok"
    is IntArray -> "int[${value.size}] ${value.take(MAX_ARRAY_VALUES)}"
    else -> "$value"
}

/** @return What was thrown and from where, with what reflection wrapped unwrapped */
private fun throwableTextOf(throwable: Throwable): String {
    val thrown = if (throwable is InvocationTargetException) throwable.cause ?: throwable else throwable
    val frames = thrown.stackTrace.take(MAX_STACK_FRAMES).joinToString(" < ")
    val cause = thrown.cause?.let { ", caused by ${it.javaClass.name}: ${it.message}" }.orEmpty()
    return "${thrown.javaClass.name}: ${thrown.message} at $frames$cause"
}

private const val MAX_ARRAY_VALUES = 64
private const val MAX_STACK_FRAMES = 4
