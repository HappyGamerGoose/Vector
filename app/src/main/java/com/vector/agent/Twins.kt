package com.vector.agent

/**
 * Something on the screen, for telling things of the same name apart.
 *
 * @param path what it is in, as numbers from the outside inwards.
 * @param x from its left to its right edge, in pixels.
 * @param y from its top to its bottom edge.
 */
class Part(val text: String, val path: List<Int>, val x: IntRange, val y: IntRange) {
    private val middle get() = (y.first + y.last) / 2
    val height get() = y.last - y.first

    fun isOnLineOf(other: Part) = y.first < other.middle && y.last > other.middle

    fun isIn(container: List<Int>) = path.size >= container.size && path.subList(0, container.size) == container

    fun isOverOrUnder(other: Part) = x.first < other.x.last && x.last > other.x.first

    /** How far this is above [other], or null if it isn't. They may overlap a little. */
    fun gapAbove(other: Part): Int? = (other.y.first - y.last).takeIf { y.last <= other.middle }?.coerceAtLeast(0)
}

/** The nearest text [above] and [below] something, as far as they are near enough to belong to it. */
internal class Neighbours(val above: Part?, val below: Part?, private val target: Part) {
    private fun gap(one: Part?, other: Part?) = one?.let { a -> other?.let(a::gapAbove) }

    /** Negative if the one above is clearly nearer, and positive if the one below is. People tell what belongs together by that. */
    val side: Int get() {
        val up = gap(above, target) ?: return 0
        val down = gap(target, below) ?: return 0
        return if ((up + 1) * CLEARLY < down + 1) -1 else if ((down + 1) * CLEARLY < up + 1) 1 else 0
    }

    private companion object {
        const val CLEARLY = 1.5
    }
}

internal fun neighboursOf(target: Part, twins: List<Part>, texts: List<Part>): Neighbours {
    // Where several are next to each other, as in a shop, each has its own texts over or under it.
    val inColumns = twins.any { it.isOnLineOf(target) }
    val near = texts.filter { (!inColumns || it.isOverOrUnder(target)) && !it.isOnLineOf(target) }
    val reach = target.height * 2
    return Neighbours(
        above = near.filter { text -> text.gapAbove(target)?.let { it < reach } == true }.maxByOrNull { it.y.last },
        below = near.filter { text -> target.gapAbove(text)?.let { it < reach } == true }.minByOrNull { it.y.first },
        target,
    )
}

/**
 * The texts that say which one [target] is among its [twins], which have the same name, such as the "Delete" in every
 * row of a list. They share the smallest container with it that has none of the others in it, or else its line, or are
 * clearly nearer to it than others. That goes by all of them, because the first and the last one may lack a neighbour.
 * Empty if nothing tells, because a wrong answer would be worse than none.
 */
internal fun textsOf(target: Part, twins: List<Part>, texts: List<Part>): List<Part> {
    for (depth in target.path.size downTo 1) {
        val container = target.path.subList(0, depth)
        if (twins.any { it.isIn(container) }) break
        texts.filter { it.isIn(container) }.ifEmpty { null }?.let { return it }
    }
    if (twins.none { it.isOnLineOf(target) }) texts.filter { it.isOnLineOf(target) }.ifEmpty { null }?.let { return it }
    val all = twins + target
    val sides = all.map { neighboursOf(it, all - it, texts).side }.filter { it != 0 }.distinct()
    val side = sides.singleOrNull() ?: return emptyList()
    return listOfNotNull(neighboursOf(target, twins, texts).run { if (side < 0) above else below })
}
