package com.greypaulino.switchmonitor.data

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

/** One hand in the picture, in its pixels: the palm's centre and size, open or fist, and the tips of forefinger and thumb. */
class Hand(val x: Float, val y: Float, val size: Float, val open: Boolean, val fist: Boolean,
    val indexX: Float = 0f, val indexY: Float = 0f, val thumbX: Float = 0f, val thumbY: Float = 0f)

/** The person in the picture: their sides, the picture's size, and their face's box. */
class Body(val left: Float, val right: Float, val frame: Float, val faceX: Float, val faceBottom: Float, val faceWidth: Float, val faceHeight: Float, val tall: Float) {
    /** Two hands held before the chest: under the chin, not down where a keyboard is. */
    fun atChest(a: Hand, b: Hand): Boolean {
        val x = (a.x + b.x) / 2
        val y = (a.y + b.y) / 2
        return y > faceBottom && y < faceBottom + 2.3f * faceHeight && abs(x - faceX) < 2f * faceWidth
    }
}

/**
 * The two gestures, the same rules as on the computer (AirGesture.cs). Brightness: a fist against the other palm starts, then
 * the open hand's place across the body is the number: the middle is 50, the edge on the person's left 0, on their right 100.
 * Sound: a triangle made with both hands starts, then one hand is lowered out of the way and the other's height is the number:
 * the waist is 0, the head 100. Closing the measured hand keeps it. With the other hand left as a fist before the chest, the
 * number goes in steps of ten.
 */
class AirGesture {
    enum class Phase { WAITING, ADJUSTING, KEPT }
    enum class Kind { BRIGHTNESS, SOUND }
    var phase = Phase.WAITING; private set
    var kind = Kind.BRIGHTNESS; private set
    var value = 0; private set
    var brightnessOn = true
    var soundOn = false
    private var posed = Kind.BRIGHTNESS
    private var since = 0L          // the pose being held since then (0: not held)
    private var started = 0L
    private var palm: Hand? = null  // the open hand that is measured, where it was last seen
    private var from: Hand? = null  // brightness: the fist that started it
    private var held: Hand? = null  // the other fist kept before the chest: whole tens only
    private var body: Body? = null
    private var armed = false
    private var centre = 0f
    private var half = 1f
    private var top = 0f
    private var bottom = 1f
    private var smooth = Float.NaN
    private var speed = 0f
    private var smoothedAt = 0L
    private var palmAt = 0L
    private var movedAt = 0L
    private var aloneAt = 0L
    private var heldAt = 0L
    private var steppedAt = 0L
    private val raws = ArrayDeque<Float>()
    private val recent = ArrayDeque<Pair<Long, Int>>()

    private fun apart(a: Hand, b: Hand) = hypot(a.x - b.x, a.y - b.y)

    /** Forefinger tips touching above, thumb tips touching below, the palms well apart. */
    private fun triangle(a: Hand, b: Hand): Boolean {
        val size = maxOf(a.size, b.size)
        return hypot(a.indexX - b.indexX, a.indexY - b.indexY) < 0.6f * size && hypot(a.thumbX - b.thumbX, a.thumbY - b.thumbY) < 0.6f * size &&
            (a.thumbY + b.thumbY - a.indexY - b.indexY) / 2 > 0.35f * size && apart(a, b) > 0.8f * size
    }

    /** Which gesture two hands are beginning, if any. */
    fun pose(hands: List<Hand>, body: Body?): Kind? {
        if (hands.size != 2 || body == null || !body.atChest(hands[0], hands[1])) return null
        if (triangle(hands[0], hands[1])) return if (soundOn) Kind.SOUND else null
        return if (brightnessOn && hands.count { it.fist } == 1 && apart(hands[0], hands[1]) < 1.8f * maxOf(hands[0].size, hands[1].size)) Kind.BRIGHTNESS else null
    }

    fun see(hands: List<Hand>, now: Long, seen: Body?, current: (Kind) -> Int) {
        if (phase != Phase.ADJUSTING) {
            if (phase == Phase.KEPT && now - started < 2500) return
            val begun = pose(hands, seen)
            if (begun == null) { since = 0; return }
            if (since == 0L || begun != posed) { since = now; posed = begun }
            if (now - since < 400) return
            kind = begun; body = seen; held = null
            phase = Phase.ADJUSTING; started = now; since = 0; armed = false; smooth = Float.NaN; raws.clear(); recent.clear(); palmAt = now; movedAt = now; aloneAt = 0
            value = current(begun).coerceIn(0, 100)
            // Taken once, as the gesture starts, so the scale holds still.
            val person = seen!!
            val size = maxOf(1f, hands[0].size, hands[1].size)
            if (begun == Kind.SOUND) {
                palm = null; from = null
                top = maxOf(person.faceBottom - person.faceHeight, size / 2)
                bottom = maxOf(minOf(person.faceBottom + 2.6f * person.faceHeight, person.tall - size / 2), top + 2 * size)
                return
            }
            val open = hands.first { !it.fist }
            palm = open; from = hands.first { it.fist }
            centre = (person.left + person.right) / 2
            // Both ends must be places where a whole hand still shows.
            half = maxOf(minOf((person.right - person.left) / 2, minOf(centre, person.frame - centre) - open.size / 2), 1.5f * size)
            return
        }
        if (now - started > 20_000) { phase = Phase.WAITING; since = 0; return }
        val person = body ?: return
        if (kind == Kind.SOUND && !armed) {
            // Which hand measures is known when it is the only one left above the waist, or the other is a fist before the chest.
            val up = hands.filter { it.y < bottom + it.size / 2 && !(it.fist && person.atChest(it, it)) }
            if (up.size != 1 || !up[0].open) { aloneAt = 0; return }
            if (aloneAt == 0L) aloneAt = now
            if (now - aloneAt < 300) return
            armed = true; palm = up[0]; palmAt = now; movedAt = now
        }
        val last = palm ?: return
        // Only a clearly open hand is measured (one closing moves its centre), and not one that jumps.
        val open = hands.filter { it.open && (now - palmAt > 300 || apart(it, last) < 2f * last.size) }.minByOrNull { apart(it, last) }
        if (open != null) {
            since = 0
            palm = open
            palmAt = now
            val start = from
            if (kind == Kind.BRIGHTNESS && start != null && (hands.size == 1 || apart(open, start) > 1.5f * open.size)) {
                if (!armed) movedAt = now
                armed = true
            }
            if (!armed) return
            // Kept in mind for a moment, as the fist is not seen in every picture.
            val still = hands.firstOrNull { it.fist && person.atChest(it, it) && apart(it, open) > 1.5f * open.size }
            if (still != null) { held = still; heldAt = now } else if (now - heldAt > 600) held = null
            // The picture is not a mirror: the person's right is toward the picture's left.
            val place = if (kind == Kind.SOUND) (bottom - open.y) / (bottom - top) * 100f else 50f + (centre - open.x) / half * 50f
            var goal = follow(place, now).coerceIn(0f, 100f)
            goal = if (goal < 3f) 0f else if (goal > 97f) 100f else goal
            if (held != null) {
                val ten = Math.round(goal / 10f) * 10
                // From in between, the ten on the side the hand is going: 75 moving down lands on 70.
                if (value % 10 != 0) { value = (if (goal < value) value / 10 else value / 10 + 1) * 10; steppedAt = now }
                else if (ten != value && (ten == 0 || ten == 100 || abs(goal - value) >= 7f) && now - steppedAt >= 110) {
                    value += 10 * (ten - value).sign
                    steppedAt = now
                }
            } else if (goal == 0f || goal == 100f || abs(goal - value) >= 2f) {
                // It changes only when the hand really moved.
                val most = maxOf(2f, FASTEST * minOf(0.2f, (now - movedAt) / 1000f))
                value = Math.round(value + (goal - value).coerceIn(-most, most))
            }
            movedAt = now
            recent.addLast(now to value)
            while (recent.size > 60) recent.removeFirst()
        } else if (armed && recent.isNotEmpty() && hands.any { h ->
                h.fist && apart(h, last) < 1.2f * last.size && held.let { it == null || apart(h, it) > 0.8f * it.size } }) {
            // The palm is now a fist where it was.
            if (since == 0L) since = now
            if (now - since >= 500) {
                // The number from just before the hand began to close.
                value = recent.lastOrNull { it.first < since - 400 }?.second ?: value
                phase = Phase.KEPT; started = now; since = 0
            }
        } else since = 0
    }

    /** One Euro filter over the middle of the last three: firm while the hand is still, quick when it moves. */
    private fun follow(raw: Float, now: Long): Float {
        raws.addLast(raw)
        if (raws.size > 3) raws.removeFirst()
        val middle = raws.sorted()[raws.size / 2]
        if (smooth.isNaN()) { smooth = middle; speed = 0f; smoothedAt = now; return smooth }
        val seconds = ((now - smoothedAt) / 1000f).coerceIn(0.01f, 0.5f)
        smoothedAt = now
        fun part(cutoff: Float) = 1f / (1f + 1f / (2f * Math.PI.toFloat() * cutoff * seconds))
        speed += ((middle - smooth) / seconds - speed) * part(1f)
        smooth += (middle - smooth) * part(0.6f + 0.01f * abs(speed))
        return smooth
    }

    private companion object {
        const val FASTEST = 120f  // points a second the number may move
    }
}
