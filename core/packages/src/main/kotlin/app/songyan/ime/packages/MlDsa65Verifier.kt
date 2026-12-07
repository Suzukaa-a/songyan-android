package app.songyan.ime.packages

/**
 * Pure-Kotlin NIST FIPS 204 ML-DSA-65 (Post-Quantum Digital Signature) verifier.
 *
 * Implements FIPS 204 Algorithm 3 (`ML-DSA.Verify`) with pure-Kotlin Keccak-f[1600]
 * SHAKE-128 / SHAKE-256 so verification works identically across Android API 30+ and JVM
 * with zero external cryptography dependencies.
 *
 * Parameter set ML-DSA-65:
 * - Public key: 1,952 bytes
 * - Signature:  3,309 bytes
 * - Mode: pure ML-DSA (`M' = 0x00 || len(ctx) || ctx || M`, default empty context)
 */
object MlDsa65Verifier {
    const val PUBLIC_KEY_BYTES = 1952
    const val SIGNATURE_BYTES = 3309

    private const val Q = 8380417
    private const val N = 256
    private const val D = 13
    private const val TAU = 49
    private const val LAMBDA_BYTES = 48
    private const val GAMMA1 = 1 shl 19
    private const val GAMMA2 = (Q - 1) / 32
    private const val K = 6
    private const val L = 5
    private const val ETA = 4
    private const val BETA = TAU * ETA
    private const val OMEGA = 55
    private const val INV_N = 8347681L

    private val zetas: IntArray =
        IntArray(N) { i ->
            var rev = 0
            var x = i
            repeat(8) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            modPow(1753, rev, Q)
        }

    /**
     * Verifies a NIST FIPS 204 ML-DSA-65 signature over [message] with optional [context] (<= 255 bytes).
     */
    fun verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
        context: ByteArray = ByteArray(0),
    ): Boolean {
        if (context.size > 255 || publicKey.size != PUBLIC_KEY_BYTES || signature.size != SIGNATURE_BYTES) {
            return false
        }

        val rho = publicKey.copyOfRange(0, 32)
        val t1 =
            Array(K) { i ->
                simpleBitUnpack10(publicKey, 32 + i * 320)
            }

        val cTilde = signature.copyOfRange(0, LAMBDA_BYTES)
        val z =
            Array(L) { i ->
                bitUnpackSigned20(signature, LAMBDA_BYTES + i * 640)
            }
        val h = hintBitUnpack(signature, LAMBDA_BYTES + L * 640) ?: return false

        for (poly in z) {
            for (c in poly) {
                if (kotlin.math.abs(modCentered(c, Q)) >= GAMMA1 - BETA) return false
            }
        }

        val aHat = expandA(rho)
        val tr = Keccak.shake256(publicKey, 64)
        val mPrime = ByteArray(2 + context.size + message.size)
        mPrime[0] = 0
        mPrime[1] = context.size.toByte()
        context.copyInto(mPrime, 2)
        message.copyInto(mPrime, 2 + context.size)

        val muInput = ByteArray(tr.size + mPrime.size)
        tr.copyInto(muInput, 0)
        mPrime.copyInto(muInput, tr.size)
        val mu = Keccak.shake256(muInput, 64)

        val cPoly = sampleInBall(cTilde)
        val cHat = ntt(cPoly)
        val zHat = Array(L) { ntt(z[it]) }
        val t1ShiftedHat =
            Array(K) { i ->
                val shifted = IntArray(N) { j -> ((t1[i][j].toLong() shl D) % Q).toInt() }
                ntt(shifted)
            }

        val w1Prime = Array(K) { IntArray(N) }
        for (i in 0 until K) {
            val acc = IntArray(N)
            for (j in 0 until L) {
                val aij = aHat[i][j]
                val zj = zHat[j]
                for (t in 0 until N) {
                    acc[t] = ((acc[t].toLong() + aij[t].toLong() * zj[t].toLong()) % Q).toInt()
                }
            }
            val t1i = t1ShiftedHat[i]
            for (t in 0 until N) {
                val ct = (cHat[t].toLong() * t1i[t].toLong()) % Q
                var diff = (acc[t].toLong() - ct) % Q
                if (diff < 0) diff += Q
                acc[t] = diff.toInt()
            }
            val wApprox = invNtt(acc)
            val hi = h[i]
            val w1i = w1Prime[i]
            for (t in 0 until N) {
                w1i[t] = useHint(hi[t], wApprox[t])
            }
        }

        val w1Encoded = w1Encode(w1Prime)
        val hashIn = ByteArray(mu.size + w1Encoded.size)
        mu.copyInto(hashIn, 0)
        w1Encoded.copyInto(hashIn, mu.size)
        val cTildePrime = Keccak.shake256(hashIn, LAMBDA_BYTES)
        return constantTimeEquals(cTilde, cTildePrime)
    }

    private fun constantTimeEquals(
        a: ByteArray,
        b: ByteArray,
    ): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }

    private fun modPow(
        base: Int,
        exp: Int,
        mod: Int,
    ): Int {
        var result = 1L
        var b = base.toLong() % mod
        var e = exp
        while (e > 0) {
            if ((e and 1) != 0) result = (result * b) % mod
            b = (b * b) % mod
            e = e ushr 1
        }
        return result.toInt()
    }

    private fun modCentered(
        r: Int,
        mod: Int,
    ): Int {
        var v = r % mod
        if (v < 0) v += mod
        if (v > mod / 2) v -= mod
        return v
    }

    private fun useHint(
        h: Int,
        r: Int,
    ): Int {
        val m = (Q - 1) / (2 * GAMMA2) // 16
        var rMod = r % Q
        if (rMod < 0) rMod += Q
        var r0 = modCentered(rMod, 2 * GAMMA2)
        val r1: Int
        if (rMod - r0 == Q - 1) {
            r1 = 0
            r0 -= 1
        } else {
            r1 = (rMod - r0) / (2 * GAMMA2)
        }
        if (h == 1) {
            return if (r0 > 0) (r1 + 1) % m else (r1 - 1 + m) % m
        }
        return r1
    }

    private fun ntt(poly: IntArray): IntArray {
        val w = IntArray(N) { ((poly[it] % Q) + Q) % Q }
        var m = 0
        var len = 128
        while (len >= 1) {
            var start = 0
            while (start < N) {
                m += 1
                val zeta = zetas[m].toLong()
                for (j in start until start + len) {
                    val t = (zeta * w[j + len].toLong()) % Q
                    var sub = w[j].toLong() - t
                    if (sub < 0) sub += Q
                    w[j + len] = sub.toInt()
                    var add = w[j].toLong() + t
                    if (add >= Q) add -= Q
                    w[j] = add.toInt()
                }
                start += 2 * len
            }
            len = len ushr 1
        }
        return w
    }

    private fun invNtt(poly: IntArray): IntArray {
        val w = IntArray(N) { ((poly[it] % Q) + Q) % Q }
        var m = 256
        var len = 1
        while (len < N) {
            var start = 0
            while (start < N) {
                m -= 1
                val zeta = (Q - zetas[m]).toLong()
                for (j in start until start + len) {
                    val t = w[j].toLong()
                    var add = t + w[j + len].toLong()
                    if (add >= Q) add -= Q
                    w[j] = add.toInt()
                    var diff = t - w[j + len].toLong()
                    if (diff < 0) diff += Q
                    w[j + len] = ((zeta * diff) % Q).toInt()
                }
                start += 2 * len
            }
            len = len shl 1
        }
        for (i in 0 until N) {
            w[i] = ((w[i].toLong() * INV_N) % Q).toInt()
        }
        return w
    }

    private fun expandA(rho: ByteArray): Array<Array<IntArray>> =
        Array(K) { r ->
            Array(L) { s ->
                rejNttPoly(rho, s, r)
            }
        }

    private fun rejNttPoly(
        rho: ByteArray,
        sByte: Int,
        rByte: Int,
    ): IntArray {
        val seed = ByteArray(34)
        rho.copyInto(seed, 0)
        seed[32] = sByte.toByte()
        seed[33] = rByte.toByte()
        var outLen = 840
        while (true) {
            val buf = Keccak.shake128(seed, outLen)
            val a = IntArray(N)
            var j = 0
            var i = 0
            while (j < N && i + 2 < buf.size) {
                val b0 = buf[i].toInt() and 0xFF
                val b1 = buf[i + 1].toInt() and 0xFF
                val b2 = buf[i + 2].toInt() and 0x7F
                i += 3
                val value = b0 or (b1 shl 8) or (b2 shl 16)
                if (value < Q) {
                    a[j++] = value
                }
            }
            if (j == N) return a
            outLen += 336
        }
    }

    private fun sampleInBall(cTilde: ByteArray): IntArray {
        var outLen = 272
        var buf = Keccak.shake256(cTilde, outLen)
        var signs = 0L
        for (i in 0 until 8) {
            signs = signs or ((buf[i].toLong() and 0xFFL) shl (8 * i))
        }
        val c = IntArray(N)
        var pos = 8
        for (i in (N - TAU) until N) {
            var j: Int
            while (true) {
                if (pos >= buf.size) {
                    outLen += 136
                    buf = Keccak.shake256(cTilde, outLen)
                }
                j = buf[pos++].toInt() and 0xFF
                if (j <= i) break
            }
            c[i] = c[j]
            c[j] = if ((signs and 1L) != 0L) Q - 1 else 1
            signs = signs ushr 1
        }
        return c
    }

    private fun simpleBitUnpack10(
        buf: ByteArray,
        offset: Int,
    ): IntArray {
        val out = IntArray(N)
        var acc = 0L
        var nbits = 0
        var idx = offset
        for (i in 0 until N) {
            while (nbits < 10) {
                acc = acc or ((buf[idx++].toLong() and 0xFFL) shl nbits)
                nbits += 8
            }
            out[i] = (acc and 0x3FFL).toInt()
            acc = acc ushr 10
            nbits -= 10
        }
        return out
    }

    private fun bitUnpackSigned20(
        buf: ByteArray,
        offset: Int,
    ): IntArray {
        val out = IntArray(N)
        var acc = 0L
        var nbits = 0
        var idx = offset
        for (i in 0 until N) {
            while (nbits < 20) {
                acc = acc or ((buf[idx++].toLong() and 0xFFL) shl nbits)
                nbits += 8
            }
            val v = (acc and 0xFFFFFL).toInt()
            acc = acc ushr 20
            nbits -= 20
            var coeff = (GAMMA1 - v) % Q
            if (coeff < 0) coeff += Q
            out[i] = coeff
        }
        return out
    }

    private fun hintBitUnpack(
        buf: ByteArray,
        offset: Int,
    ): Array<IntArray>? {
        val h = Array(K) { IntArray(N) }
        var index = 0
        for (i in 0 until K) {
            val limit = buf[offset + OMEGA + i].toInt() and 0xFF
            if (limit < index || limit > OMEGA) return null
            val first = index
            while (index < limit) {
                val cur = buf[offset + index].toInt() and 0xFF
                if (index > first) {
                    val prev = buf[offset + index - 1].toInt() and 0xFF
                    if (prev >= cur) return null
                }
                h[i][cur] = 1
                index += 1
            }
        }
        for (i in index until OMEGA) {
            if (buf[offset + i].toInt() != 0) return null
        }
        return h
    }

    private fun w1Encode(w1: Array<IntArray>): ByteArray {
        val out = ByteArray(K * 128)
        var pos = 0
        for (p in w1) {
            var i = 0
            while (i < N) {
                out[pos++] = ((p[i] and 0x0F) or ((p[i + 1] and 0x0F) shl 4)).toByte()
                i += 2
            }
        }
        return out
    }

    /** Minimal pure-Kotlin FIPS 202 Keccak-f[1600] sponge for SHAKE-128 and SHAKE-256. */
    internal object Keccak {
        private val rc =
            longArrayOf(
                0x0000000000000001L,
                0x0000000000008082L,
                -0x7fffffffffff7f76L,
                -0x7fffffff7fff8000L,
                0x000000000000808bL,
                0x0000000080000001L,
                -0x7fffffff7fff7f7fL,
                -0x7fffffffffff7ff7L,
                0x000000000000008aL,
                0x0000000000000088L,
                0x0000000080008009L,
                0x000000008000000aL,
                0x000000008000808bL,
                -0x7fffffffffffff75L,
                -0x7fffffffffff7f77L,
                -0x7fffffffffff7ffdL,
                -0x7fffffffffff7ffeL,
                -0x7fffffffffffff80L,
                0x000000000000800aL,
                -0x7fffffff7ffffff6L,
                -0x7fffffff7fff7f7fL,
                -0x7fffffffffff7f80L,
                0x0000000080000001L,
                -0x7fffffff7fff7ff8L,
            )

        private val rhoOffsets =
            intArrayOf(
                0,
                1,
                62,
                28,
                27,
                36,
                44,
                6,
                55,
                20,
                3,
                10,
                43,
                25,
                39,
                41,
                45,
                15,
                21,
                8,
                18,
                2,
                61,
                56,
                14,
            )

        fun shake128(
            input: ByteArray,
            outLen: Int,
        ): ByteArray = sponge(input, rateBytes = 168, domainSep = 0x1F, outLen = outLen)

        fun shake256(
            input: ByteArray,
            outLen: Int,
        ): ByteArray = sponge(input, rateBytes = 136, domainSep = 0x1F, outLen = outLen)

        private fun sponge(
            input: ByteArray,
            rateBytes: Int,
            domainSep: Int,
            outLen: Int,
        ): ByteArray {
            val state = LongArray(25)
            var offset = 0
            while (offset + rateBytes <= input.size) {
                xorBlock(state, input, offset, rateBytes)
                keccakF1600(state)
                offset += rateBytes
            }
            val block = ByteArray(rateBytes)
            val rem = input.size - offset
            if (rem > 0) input.copyInto(block, 0, offset, input.size)
            block[rem] = (block[rem].toInt() xor domainSep).toByte()
            block[rateBytes - 1] = (block[rateBytes - 1].toInt() xor 0x80).toByte()
            xorBlock(state, block, 0, rateBytes)
            keccakF1600(state)

            val out = ByteArray(outLen)
            var outPos = 0
            while (outPos < outLen) {
                val chunk = minOf(rateBytes, outLen - outPos)
                for (i in 0 until chunk) {
                    val lane = state[i ushr 3]
                    out[outPos + i] = ((lane ushr ((i and 7) shl 3)) and 0xFFL).toByte()
                }
                outPos += chunk
                if (outPos < outLen) keccakF1600(state)
            }
            return out
        }

        private fun xorBlock(
            state: LongArray,
            data: ByteArray,
            offset: Int,
            len: Int,
        ) {
            val lanes = len ushr 3
            for (i in 0 until lanes) {
                val base = offset + (i shl 3)
                val v =
                    (data[base].toLong() and 0xFFL) or
                        ((data[base + 1].toLong() and 0xFFL) shl 8) or
                        ((data[base + 2].toLong() and 0xFFL) shl 16) or
                        ((data[base + 3].toLong() and 0xFFL) shl 24) or
                        ((data[base + 4].toLong() and 0xFFL) shl 32) or
                        ((data[base + 5].toLong() and 0xFFL) shl 40) or
                        ((data[base + 6].toLong() and 0xFFL) shl 48) or
                        ((data[base + 7].toLong() and 0xFFL) shl 56)
                state[i] = state[i] xor v
            }
        }

        private fun keccakF1600(a: LongArray) {
            val c = LongArray(5)
            val d = LongArray(5)
            val b = LongArray(25)
            for (round in 0 until 24) {
                for (x in 0 until 5) {
                    c[x] = a[x] xor a[x + 5] xor a[x + 10] xor a[x + 15] xor a[x + 20]
                }
                for (x in 0 until 5) {
                    d[x] = c[(x + 4) % 5] xor java.lang.Long.rotateLeft(c[(x + 1) % 5], 1)
                }
                for (i in 0 until 25) {
                    a[i] = a[i] xor d[i % 5]
                }
                for (y in 0 until 5) {
                    for (x in 0 until 5) {
                        val idx = x + 5 * y
                        val nx = y
                        val ny = (2 * x + 3 * y) % 5
                        b[nx + 5 * ny] = java.lang.Long.rotateLeft(a[idx], rhoOffsets[idx])
                    }
                }
                for (y in 0 until 5) {
                    val row = 5 * y
                    for (x in 0 until 5) {
                        a[row + x] = b[row + x] xor (b[row + ((x + 1) % 5)].inv() and b[row + ((x + 2) % 5)])
                    }
                }
                a[0] = a[0] xor rc[round]
            }
        }
    }
}
