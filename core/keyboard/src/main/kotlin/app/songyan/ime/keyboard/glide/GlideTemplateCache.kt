package app.songyan.ime.keyboard.glide

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Geometry-keyed lazy per-bucket template cache shared by [EnglishGlideDecoder] and
 * [PinyinGlideDecoder].
 *
 * Only the active keyboard layout geometry is retained in memory; changing `keyCenters` replaces
 * the active [GeometrySnapshot] so prior orientations or layouts do not accumulate. Each bucket's
 * templates are materialized lazily on first access into flat packed [FloatArray] buffers and
 * reused across subsequent preview frames and swipes without recomputing `buildWordTemplate`.
 *
 * Thread-safe for concurrent preview and finish decodes running on `Dispatchers.Default`.
 */
internal class GlideTemplateCache(
    private val bucketCount: Int,
) {
    /**
     * Flat packed template buffers for every static lexicon entry in a single `(startKey, endKey)`
     * bucket. Entry `i` occupies `[i * SAMPLE_COUNT, (i + 1) * SAMPLE_COUNT)` in [locX], [locY],
     * [shapeX], and [shapeY], with arc length [tplLengthKeys]`[i]` (`< 0f` when invalid on the
     * active keyboard).
     */
    class PackedBucketTemplates(
        val entryCount: Int,
        val locX: FloatArray,
        val locY: FloatArray,
        val shapeX: FloatArray,
        val shapeY: FloatArray,
        val tplLengthKeys: FloatArray,
    )

    /**
     * Deterministic geometry fingerprint derived from normalized key centers (`x / keyWidth`,
     * `y / keyHeight`), key presence, and average `keyWidth`/`keyHeight`, ignoring `transport`.
     */
    class GeometryKey private constructor(
        private val presentMask: Int,
        private val keyWidthBits: Int,
        private val keyHeightBits: Int,
        private val normCoordsBits: IntArray,
        private val hash: Int,
    ) {
        /** Allocation-free equality check against [keyMap] for steady-layout cache hits. */
        fun matches(keyMap: GlideGeometry.KeyMap): Boolean {
            if (keyWidthBits != canonicalFloatBits(keyMap.keyWidth)) return false
            if (keyHeightBits != canonicalFloatBits(keyMap.keyHeight)) return false
            val w = keyMap.keyWidth
            val h = keyMap.keyHeight
            for (i in 0 until GlideGeometry.KEY_COUNT) {
                val k = keyMap.centerAt(i)
                val present = (presentMask and (1 shl i)) != 0
                if ((k != null) != present) return false
                if (k != null) {
                    if (normCoordsBits[i * 2] != canonicalFloatBits(k.x / w)) return false
                    if (normCoordsBits[i * 2 + 1] != canonicalFloatBits(k.y / h)) return false
                }
            }
            return true
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is GeometryKey) return false
            return hash == other.hash &&
                presentMask == other.presentMask &&
                keyWidthBits == other.keyWidthBits &&
                keyHeightBits == other.keyHeightBits &&
                normCoordsBits.contentEquals(other.normCoordsBits)
        }

        override fun hashCode(): Int = hash

        companion object {
            fun from(keyMap: GlideGeometry.KeyMap): GeometryKey {
                val w = keyMap.keyWidth
                val h = keyMap.keyHeight
                val wBits = canonicalFloatBits(w)
                val hBits = canonicalFloatBits(h)
                var mask = 0
                val coords = IntArray(GlideGeometry.KEY_COUNT * 2)
                var hash = 31 * wBits + hBits
                for (i in 0 until GlideGeometry.KEY_COUNT) {
                    val k = keyMap.centerAt(i)
                    if (k != null) {
                        mask = mask or (1 shl i)
                        val nxBits = canonicalFloatBits(k.x / w)
                        val nyBits = canonicalFloatBits(k.y / h)
                        coords[i * 2] = nxBits
                        coords[i * 2 + 1] = nyBits
                        hash = 31 * hash + nxBits
                        hash = 31 * hash + nyBits
                    }
                }
                hash = 31 * hash + mask
                return GeometryKey(mask, wBits, hBits, coords, hash)
            }

            private fun canonicalFloatBits(v: Float): Int = (if (v == 0f) 0f else v).toBits()
        }
    }

    /** Immutable-key snapshot holding lazily populated packed buckets for one layout geometry. */
    inner class GeometrySnapshot internal constructor(
        val key: GeometryKey,
        bucketCount: Int,
    ) {
        private val buckets = AtomicReferenceArray<PackedBucketTemplates>(bucketCount)

        /**
         * Returns the cached [PackedBucketTemplates] for [bucketIdx], building and publishing it
         * lazily on first access for this geometry snapshot.
         */
        inline fun getOrBuild(
            bucketIdx: Int,
            keyMap: GlideGeometry.KeyMap,
            entryCount: Int,
            wordAt: (Int) -> String,
        ): PackedBucketTemplates {
            if (entryCount == 0) return EMPTY_BUCKET
            val cached = getBucket(bucketIdx)
            if (cached != null) return cached
            val built = buildBucket(keyMap, entryCount, wordAt)
            return publishBucket(bucketIdx, built)
        }

        @PublishedApi
        internal fun getBucket(bucketIdx: Int): PackedBucketTemplates? = buckets.get(bucketIdx)

        @PublishedApi
        internal fun publishBucket(
            bucketIdx: Int,
            built: PackedBucketTemplates,
        ): PackedBucketTemplates =
            if (buckets.compareAndSet(bucketIdx, null, built)) {
                built
            } else {
                buckets.get(bucketIdx) ?: built
            }

        @PublishedApi
        internal inline fun buildBucket(
            keyMap: GlideGeometry.KeyMap,
            entryCount: Int,
            wordAt: (Int) -> String,
        ): PackedBucketTemplates {
            val samples = GlideGeometry.SAMPLE_COUNT
            val totalSamples = entryCount * samples
            val locX = FloatArray(totalSamples)
            val locY = FloatArray(totalSamples)
            val shapeX = FloatArray(totalSamples)
            val shapeY = FloatArray(totalSamples)
            val tplLengthKeys = FloatArray(entryCount)

            val tmpRawX = FloatArray(32)
            val tmpRawY = FloatArray(32)
            val tplLocX = FloatArray(samples)
            val tplLocY = FloatArray(samples)
            val tplShapeX = FloatArray(samples)
            val tplShapeY = FloatArray(samples)

            for (i in 0 until entryCount) {
                val len =
                    GlideGeometry.buildWordTemplate(
                        word = wordAt(i),
                        keyMap = keyMap,
                        tmpRawX = tmpRawX,
                        tmpRawY = tmpRawY,
                        outLocX = tplLocX,
                        outLocY = tplLocY,
                        outShapeX = tplShapeX,
                        outShapeY = tplShapeY,
                    )
                tplLengthKeys[i] = len
                if (len >= 0f) {
                    val base = i * samples
                    tplLocX.copyInto(locX, base)
                    tplLocY.copyInto(locY, base)
                    tplShapeX.copyInto(shapeX, base)
                    tplShapeY.copyInto(shapeY, base)
                }
            }
            recordBucketBuild(entryCount)
            return PackedBucketTemplates(
                entryCount = entryCount,
                locX = locX,
                locY = locY,
                shapeX = shapeX,
                shapeY = shapeY,
                tplLengthKeys = tplLengthKeys,
            )
        }

        internal fun materializedCount(): Int {
            var count = 0
            for (i in 0 until buckets.length()) {
                if (buckets.get(i) != null) count++
            }
            return count
        }
    }

    @Volatile
    private var active: GeometrySnapshot? = null

    private val bucketBuilds = AtomicLong(0L)
    private val templateBuilds = AtomicLong(0L)
    private val geometryInvalidations = AtomicLong(0L)

    internal val bucketBuildCount: Long
        get() = bucketBuilds.get()

    internal val templateBuildCount: Long
        get() = templateBuilds.get()

    internal val geometryInvalidationCount: Long
        get() = geometryInvalidations.get()

    internal val materializedBucketCount: Int
        get() = active?.materializedCount() ?: 0

    @PublishedApi
    internal fun recordBucketBuild(entryCount: Int) {
        bucketBuilds.incrementAndGet()
        templateBuilds.addAndGet(entryCount.toLong())
    }

    /**
     * Drops the active [GeometrySnapshot] so cached template buffers can be reclaimed by GC.
     * In-flight decodes holding a snapshot reference finish cleanly and subsequent decodes
     * rebuild accessed buckets lazily.
     */
    fun clear() {
        if (active == null) return
        synchronized(this) {
            active = null
        }
    }

    /**
     * Returns the [GeometrySnapshot] matching [keyMap], replacing the active snapshot whenever
     * normalized key geometry changes so stale layouts are immediately discarded.
     */
    fun snapshotFor(keyMap: GlideGeometry.KeyMap): GeometrySnapshot {
        val current = active
        if (current != null && current.key.matches(keyMap)) return current
        val nextKey = GeometryKey.from(keyMap)
        synchronized(this) {
            val existing = active
            if (existing != null && existing.key == nextKey) return existing
            if (existing != null) geometryInvalidations.incrementAndGet()
            val next = GeometrySnapshot(nextKey, bucketCount)
            active = next
            return next
        }
    }

    companion object {
        @PublishedApi
        internal val EMPTY_BUCKET =
            PackedBucketTemplates(
                entryCount = 0,
                locX = FloatArray(0),
                locY = FloatArray(0),
                shapeX = FloatArray(0),
                shapeY = FloatArray(0),
                tplLengthKeys = FloatArray(0),
            )
    }
}
