package app.songyan.ime.packages

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Pure-Kotlin RFC 8032 Ed25519 signature verifier.
 *
 * Android's JCA `KeyFactory.getInstance("Ed25519")` resolves to `AndroidKeyStore` on API 33+, which
 * rejects software `X509EncodedKeySpec` public keys. Keeping verification in pure Kotlin guarantees
 * identical hybrid (`ML-DSA-65` + `Ed25519`) enforcement across all Android API 30+ devices and JVM.
 */
internal object Ed25519Verifier {
    const val PUBLIC_KEY_BYTES = 32
    const val SIGNATURE_BYTES = 64

    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L =
        BigInteger.ONE.shiftLeft(252).add(
            BigInteger("27742317777372353535851937790883648493"),
        )
    private val D =
        BigInteger
            .valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P))
            .mod(P)
    private val TWO_D = D.shiftLeft(1).mod(P)
    private val EXP_P_MINUS_5_OVER_8 = P.subtract(BigInteger.valueOf(5)).shiftRight(3)
    private val SQRT_M1 = BigInteger.TWO.modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

    private val BASE_X =
        BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202")
    private val BASE_Y =
        BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960")
    private val BASE = Point(BASE_X, BASE_Y, BigInteger.ONE, BASE_X.multiply(BASE_Y).mod(P))
    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    private class Point(
        val x: BigInteger,
        val y: BigInteger,
        val z: BigInteger,
        val t: BigInteger,
    )

    fun verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        if (publicKey.size != PUBLIC_KEY_BYTES || signature.size != SIGNATURE_BYTES) return false
        val rBytes = signature.copyOfRange(0, 32)
        val s = decodeLittleEndian(signature, 32, 32)
        if (s >= L) return false

        val aPoint = decodePoint(publicKey) ?: return false
        val rPoint = decodePoint(rBytes) ?: return false

        val digest = MessageDigest.getInstance("SHA-512")
        digest.update(rBytes)
        digest.update(publicKey)
        digest.update(message)
        val k = decodeLittleEndian(digest.digest(), 0, 64).mod(L)

        val lhs = scalarMul(BASE, s)
        val rhs = add(rPoint, scalarMul(aPoint, k))
        return pointsEqual(lhs, rhs)
    }

    private fun decodeLittleEndian(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): BigInteger {
        val be = ByteArray(length)
        for (i in 0 until length) {
            be[length - 1 - i] = bytes[offset + i]
        }
        return BigInteger(1, be)
    }

    private fun decodePoint(encoded: ByteArray): Point? {
        if (encoded.size != 32) return null
        val xSign = (encoded[31].toInt() ushr 7) and 1
        val yBytes = encoded.copyOf()
        yBytes[31] = (yBytes[31].toInt() and 0x7F).toByte()
        val y = decodeLittleEndian(yBytes, 0, 32)
        if (y >= P) return null

        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)

        val v3 =
            v
                .multiply(v)
                .mod(P)
                .multiply(v)
                .mod(P)
        val v7 =
            v3
                .multiply(v3)
                .mod(P)
                .multiply(v)
                .mod(P)
        var x =
            u
                .multiply(v3)
                .mod(P)
                .multiply(u.multiply(v7).mod(P).modPow(EXP_P_MINUS_5_OVER_8, P))
                .mod(P)

        val vx2 =
            v
                .multiply(x)
                .mod(P)
                .multiply(x)
                .mod(P)
        if (vx2 != u) {
            if (vx2 != P.subtract(u).mod(P)) return null
            x = x.multiply(SQRT_M1).mod(P)
        }
        if (x.signum() == 0 && xSign == 1) return null
        if (x.testBit(0) != (xSign == 1)) {
            x = P.subtract(x)
        }
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun add(
        p1: Point,
        p2: Point,
    ): Point {
        val a =
            p1.y
                .subtract(p1.x)
                .multiply(p2.y.subtract(p2.x))
                .mod(P)
        val b =
            p1.y
                .add(p1.x)
                .multiply(p2.y.add(p2.x))
                .mod(P)
        val c =
            TWO_D
                .multiply(p1.t)
                .mod(P)
                .multiply(p2.t)
                .mod(P)
        val d =
            BigInteger.TWO
                .multiply(p1.z)
                .mod(P)
                .multiply(p2.z)
                .mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        return Point(
            x = e.multiply(f).mod(P),
            y = g.multiply(h).mod(P),
            z = f.multiply(g).mod(P),
            t = e.multiply(h).mod(P),
        )
    }

    private fun scalarMul(
        point: Point,
        scalar: BigInteger,
    ): Point {
        var result = IDENTITY
        var addend = point
        var k = scalar
        while (k.signum() > 0) {
            if (k.testBit(0)) {
                result = add(result, addend)
            }
            addend = add(addend, addend)
            k = k.shiftRight(1)
        }
        return result
    }

    private fun pointsEqual(
        p1: Point,
        p2: Point,
    ): Boolean =
        p1.x.multiply(p2.z).mod(P) == p2.x.multiply(p1.z).mod(P) &&
            p1.y.multiply(p2.z).mod(P) == p2.y.multiply(p1.z).mod(P)
}
