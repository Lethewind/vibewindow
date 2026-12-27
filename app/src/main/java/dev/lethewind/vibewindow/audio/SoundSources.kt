package dev.lethewind.vibewindow.audio

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

internal fun interface SoundSource {
    fun next(): Float
}

// Independent xorshift streams keep one track's timing independent of the mix.
private class Noise(private var state: Int) {
    fun next(): Float {
        var bits = state
        bits = bits xor (bits shl 13)
        bits = bits xor (bits ushr 17)
        bits = bits xor (bits shl 5)
        state = bits
        return bits * (1f / 2147483648f)
    }

    fun interval(mean: Int): Int = (mean * (1f + 0.85f * next())).toInt()
}

internal class Rain : SoundSource {
    private val noise = Noise(0x49e8ac)
    private var wash = 0f
    private var spray = 0f
    private var drop = 0f
    private var untilDrop = 0

    override fun next(): Float {
        val water = noise.next()
        wash += 0.06f * (water - wash)
        spray += 0.55f * (water - spray)
        if (--untilDrop <= 0) {
            untilDrop = noise.interval(650)
            drop = 0.34f + 0.21f * noise.next()
        }
        drop *= 0.984f
        return 0.37f * wash + (0.17f + drop) * spray
    }
}

internal class Thunder : SoundSource {
    private val noise = Noise(0x4bbfac1)
    private var untilStrike = 0
    private var echoIn = 0
    private var energy = 0f
    private var envelope = 0f
    private var cloud = 0f
    private var rumble = 0f

    override fun next(): Float {
        if (--untilStrike <= 0) {
            untilStrike = noise.interval(9 * SAMPLE_RATE)
            echoIn = noise.interval(SAMPLE_RATE / 2)
            energy = 1f
        }
        if (--echoIn == 0) energy += 0.52f
        energy *= 0.999989f
        envelope += 0.0014f * (energy - envelope)
        cloud += 0.031f * (noise.next() - cloud)
        rumble += 0.012f * (cloud - rumble)
        return (0.16f + envelope) * (3.5f * rumble + 0.32f * cloud)
    }
}

internal class Fire : SoundSource {
    private val noise = Noise(0x71636e)
    private var flame = 0f
    private var ember = 0f
    private var crackle = 0f
    private var untilPop = 0

    override fun next(): Float {
        val wood = noise.next()
        flame += 0.034f * (wood - flame)
        ember += 0.26f * (wood - ember)
        if (--untilPop <= 0) {
            untilPop = noise.interval(3900)
            crackle = 0.35f + 0.27f * noise.next()
        }
        crackle *= 0.975f
        return 0.81f * flame + 0.12f * ember + wood * crackle
    }
}

internal class Rail : SoundSource {
    private val noise = Noise(0x27eb1a)
    private var untilJoint = 0
    private var secondAxle = false
    private var impact = 0f
    private var carriage = 0f
    private var wheel = 0f

    override fun next(): Float {
        // Each wheelset hits the same joint twice, then coasts to the next.
        if (--untilJoint <= 0) {
            untilJoint = if (secondAxle) 16600 else 4650
            impact = if (secondAxle) 0.69f else 1f
            secondAxle = !secondAxle
        }
        impact *= 0.9988f
        val vibration = noise.next()
        carriage += 0.021f * (vibration - carriage)
        wheel += 0.35f * (vibration - wheel)
        return (0.96f + impact) * carriage + (0.09f + impact * 0.86f) * wheel
    }
}

internal class Wind(seed: Int) : SoundSource {
    private val noise = Noise(seed)
    private var gust = 0.7f
    private var strength = 0.7f
    private var untilGust = 0
    private var air = 0f
    private var low = 0f

    override fun next(): Float {
        if (--untilGust <= 0) {
            untilGust = noise.interval(2 * SAMPLE_RATE)
            strength = 0.72f + 0.35f * noise.next()
        }
        gust += 0.000045f * (strength - gust)
        air += (0.045f + gust * 0.04f) * (noise.next() - air)
        low += 0.015f * (air - low)
        return gust * (0.48f * air + 0.78f * low)
    }
}

private class Oscillator(frequency: Float) {
    private var phase = 0f
    private var step = frequency * TABLE_SIZE / SAMPLE_RATE

    fun tune(frequency: Float) {
        step = frequency * TABLE_SIZE / SAMPLE_RATE
    }

    fun next(speed: Float = 1f): Float {
        val index = phase.toInt()
        val value = sine[index] + (sine[index + 1] - sine[index]) * (phase - index)
        phase += step * speed
        if (phase >= TABLE_SIZE) phase -= TABLE_SIZE
        return value
    }

    private companion object {
        const val TABLE_SIZE = 2048
        val sine = FloatArray(TABLE_SIZE + 1) { sin(it * 2 * PI / TABLE_SIZE).toFloat() }
    }
}

/** Two banks of sustained tones overlap. Voicings are generated locally, with
 * slow pitch drift shared by the oscillators to emulate tape wow. */
internal class ChordPad : SoundSource {
    private val noise = Noise(0x6513cb)
    private val wow = Oscillator(0.37f)
    private val flutter = Oscillator(4.7f)
    private var current = chord()
    private var upcoming = chord()
    private var frame = 0
    private var warmth = 0f

    private fun chord(): Array<Oscillator> {
        val tones = Array(4) { Oscillator(0f) }
        tune(tones)
        return tones
    }

    private fun tune(tones: Array<Oscillator>) {
        val root = 146.83f * if (noise.next() > 0f) 1f else 0.74915f
        val third = if (noise.next() > 0f) 3 else 4
        val color = if (noise.next() > 0f) 14 else 17
        tones[0].tune(root)
        tones[1].tune(root * 1.501f)
        tones[2].tune(root * 2f.pow((12 + third) / 12f))
        tones[3].tune(root * 2f.pow(color / 12f))
    }

    override fun next(): Float {
        val speed = 1f + 0.0024f * wow.next() + 0.0006f * flutter.next()
        val blend = ((frame - SAMPLE_RATE * 5) / (SAMPLE_RATE * 2f)).coerceAtLeast(0f)
        var sound = 0f
        for (i in current.indices) {
            val tone = current[i].next(speed)
            sound += if (blend > 0f) tone + (upcoming[i].next(speed) - tone) * blend else tone
        }
        if (++frame == 7 * SAMPLE_RATE) {
            frame = 0
            val old = current
            current = upcoming
            upcoming = old
            tune(upcoming)
        }
        warmth += 0.12f * (sound - warmth)
        return 0.095f * warmth / (1f + 0.05f * warmth * warmth) + 0.003f * noise.next()
    }
}

internal class Chime {
    private val fundamental = Oscillator(740f)
    private val partial = Oscillator(1837f)
    private var amplitude = 0f
    private var remaining = 0
    val ringing: Boolean get() = remaining > 0

    fun strike() {
        remaining = SAMPLE_RATE * 2
    }

    fun silence() {
        amplitude = 0f
        remaining = 0
    }

    fun next(): Float {
        if (remaining == 0) return 0f
        if (remaining > SAMPLE_RATE * 2 - 240) {
            amplitude += (0.16f - amplitude) * 0.02f
        } else {
            amplitude *= 0.99990f
        }
        remaining--
        return amplitude * (fundamental.next() + 1.8f * amplitude * partial.next())
    }
}
