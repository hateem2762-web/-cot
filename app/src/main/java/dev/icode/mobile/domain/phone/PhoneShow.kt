package dev.icode.mobile.domain.phone

/**
 * "Show me" (off by default): the assistant draws on the screen where the user should act, and does not
 * act itself. Only two shapes: a circle to tap, an arrow to swipe or drag.
 */
data class PhoneMark(val from: PhoneBounds, val label: String, val to: PhoneBounds? = null, val arrow: Boolean = false)

/** Why a drawing went away. */
enum class PhoneShowEnd { Touched, Changed, Stopped, TimedOut }

object PhoneShow {
    private val STOP_WORDS = setOf("dur", "tamam", "kapat", "stop", "okay", "ok")

    /** Only a stop word said by itself: a spoken sentence that merely holds one is not a command. */
    fun isStop(heard: String): Boolean = heard.trim().trimEnd('.', '!').lowercase() in STOP_WORDS
    const val MAX_MARKS = 4
    private const val MAX_LABEL = 40

    /** Where a line points: an element by its number, or a point of the last picture. */
    sealed interface Target {
        data class Element(val number: Int) : Target
        data class Point(val x: Int, val y: Int) : Target
    }

    /** One wanted mark, before its targets are places on the screen. */
    data class Wanted(val arrow: Boolean, val from: Target, val to: Target?, val direction: PhoneDirection?, val label: String)

    /**
     * One mark a line: `circle 5 | label`, `arrow 5 down | label`, `arrow 5 9 | label`; `x,y` in place of
     * an element's number is a point of the picture. Null when a line is none of these.
     */
    fun parse(text: String): List<Wanted>? {
        val lines = text.split('\n', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || lines.size > MAX_MARKS) return null
        return lines.map { line ->
            val words = line.substringBefore('|').trim().split(Regex("\\s+"))
            val label = line.substringAfter('|', "").trim().take(MAX_LABEL)
            val from = words.getOrNull(1)?.let(::target) ?: return null
            when (words[0].lowercase()) {
                "circle" -> if (words.size == 2) Wanted(false, from, null, null, label) else return null
                "arrow" -> {
                    if (words.size != 3) return null
                    val direction = PhoneDirection.entries.firstOrNull { it.name.equals(words[2], ignoreCase = true) }
                    val to = if (direction == null) target(words[2]) ?: return null else null
                    Wanted(true, from, to, direction, label)
                }
                else -> return null
            }
        }
    }

    private fun target(word: String): Target? {
        if (',' !in word) return word.toIntOrNull()?.takeIf { it > 0 }?.let(Target::Element)
        val x = word.substringBefore(',').toIntOrNull() ?: return null
        val y = word.substringAfter(',').toIntOrNull() ?: return null
        return Target.Point(x, y)
    }
}
