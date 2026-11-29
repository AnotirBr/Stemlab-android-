package com.anotir.stemlab.dsp

/** Pull-based stereo float source in the range [-1, 1]. */
interface StereoSource {
    /** Total number of frames (samples per channel) this source will deliver. */
    val length: Long

    /**
     * Reads up to [count] frames into [left]/[right] starting at [offset].
     * Returns the number of frames read; fewer than [count] means end of stream.
     */
    fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int
}

/** Push-based stereo float sink. */
interface StereoSink {
    fun write(left: FloatArray, right: FloatArray, offset: Int, count: Int)
}

/** In-memory source, handy for tests and small clips. */
class ArrayStereoSource(private val left: FloatArray, private val right: FloatArray) : StereoSource {
    init {
        require(left.size == right.size)
    }

    private var position = 0
    override val length: Long get() = left.size.toLong()

    override fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
        val n = minOf(count, this.left.size - position)
        if (n <= 0) return 0
        System.arraycopy(this.left, position, left, offset, n)
        System.arraycopy(this.right, position, right, offset, n)
        position += n
        return n
    }
}

/** Growable in-memory sink. */
class ArrayStereoSink : StereoSink {
    var left = FloatArray(1024); private set
    var right = FloatArray(1024); private set
    var size = 0; private set

    override fun write(left: FloatArray, right: FloatArray, offset: Int, count: Int) {
        ensure(size + count)
        System.arraycopy(left, offset, this.left, size, count)
        System.arraycopy(right, offset, this.right, size, count)
        size += count
    }

    private fun ensure(capacity: Int) {
        if (capacity <= left.size) return
        var n = left.size
        while (n < capacity) n *= 2
        left = left.copyOf(n)
        right = right.copyOf(n)
    }
}
