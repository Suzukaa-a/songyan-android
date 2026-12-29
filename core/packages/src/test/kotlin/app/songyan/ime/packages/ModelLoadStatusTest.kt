package app.songyan.ime.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLoadStatusTest {
    @Test
    fun mapsAllNativeStatusCodesAndFallbacksSafely() {
        assertEquals(ModelLoadStatus.OK, ModelLoadStatus.fromCode(0))
        assertEquals(ModelLoadStatus.NOT_CONFIGURED, ModelLoadStatus.fromCode(1))
        assertEquals(ModelLoadStatus.FILE_NOT_FOUND, ModelLoadStatus.fromCode(2))
        assertEquals(ModelLoadStatus.IO_OR_MMAP_FAILED, ModelLoadStatus.fromCode(3))
        assertEquals(ModelLoadStatus.INVALID_HEADER_OR_CORRUPT, ModelLoadStatus.fromCode(4))
        assertEquals(ModelLoadStatus.UNSUPPORTED_VERSION, ModelLoadStatus.fromCode(5))
        assertEquals(ModelLoadStatus.OUT_OF_MEMORY, ModelLoadStatus.fromCode(6))
        assertEquals(ModelLoadStatus.IO_OR_MMAP_FAILED, ModelLoadStatus.fromCode(99))
        assertEquals(ModelLoadStatus.IO_OR_MMAP_FAILED, ModelLoadStatus.fromCode(-1))

        assertFalse(ModelLoadStatus.OK.isFailure)
        assertFalse(ModelLoadStatus.NOT_CONFIGURED.isFailure)
        assertTrue(ModelLoadStatus.FILE_NOT_FOUND.isFailure)
        assertTrue(ModelLoadStatus.IO_OR_MMAP_FAILED.isFailure)
        assertTrue(ModelLoadStatus.INVALID_HEADER_OR_CORRUPT.isFailure)
        assertTrue(ModelLoadStatus.UNSUPPORTED_VERSION.isFailure)
        assertTrue(ModelLoadStatus.OUT_OF_MEMORY.isFailure)
    }

    @Test
    fun runtimeReceiptRoundTripsAndPrioritizesModelFailure() {
        val receipt =
            ModelRuntimeReceipt(
                schemaId = "songyan_pinyin",
                neuralModelName = "songyan_lm_30m.sylm",
                neuralStatusCode = ModelLoadStatus.INVALID_HEADER_OR_CORRUPT.code,
                grammarModelName = "songyan_gram_12m.sygr",
                grammarStatusCode = ModelLoadStatus.FILE_NOT_FOUND.code,
                updatedAtEpochMs = 1_700_000_000_000L,
            )
        val decoded = ModelRuntimeReceipt.decode(receipt.encode())
        assertEquals(receipt, decoded)
        assertEquals(ModelLoadStatus.INVALID_HEADER_OR_CORRUPT, decoded!!.primaryFailureStatus)

        val grammarOnlyFailure =
            receipt.copy(
                neuralStatusCode = ModelLoadStatus.OK.code,
                grammarStatusCode = ModelLoadStatus.UNSUPPORTED_VERSION.code,
            )
        assertEquals(ModelLoadStatus.UNSUPPORTED_VERSION, grammarOnlyFailure.primaryFailureStatus)

        val healthy =
            receipt.copy(
                neuralStatusCode = ModelLoadStatus.OK.code,
                grammarStatusCode = ModelLoadStatus.NOT_CONFIGURED.code,
            )
        assertNull(healthy.primaryFailureStatus)

        assertNull(ModelRuntimeReceipt.decode(null))
        assertNull(ModelRuntimeReceipt.decode("   "))
        assertNull(ModelRuntimeReceipt.decode("{not-json"))
    }
}
