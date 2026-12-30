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
        assertEquals(ModelLoadStatus.UNREADABLE, ModelLoadStatus.fromCode(1))
        assertEquals(ModelLoadStatus.CORRUPT_OR_INCOMPATIBLE, ModelLoadStatus.fromCode(2))
        assertEquals(ModelLoadStatus.OUT_OF_MEMORY, ModelLoadStatus.fromCode(3))
        assertEquals(ModelLoadStatus.UNREADABLE, ModelLoadStatus.fromCode(99))
        assertEquals(ModelLoadStatus.UNREADABLE, ModelLoadStatus.fromCode(-1))

        assertFalse(ModelLoadStatus.OK.isFailure)
        assertTrue(ModelLoadStatus.UNREADABLE.isFailure)
        assertTrue(ModelLoadStatus.CORRUPT_OR_INCOMPATIBLE.isFailure)
        assertTrue(ModelLoadStatus.OUT_OF_MEMORY.isFailure)
    }

    @Test
    fun runtimeReceiptRoundTripsAndPrioritizesModelFailure() {
        val receipt =
            ModelRuntimeReceipt(
                schemaId = "songyan_pinyin",
                neuralModelName = "songyan_lm_30m.sylm",
                neuralStatusCode = ModelLoadStatus.CORRUPT_OR_INCOMPATIBLE.code,
                grammarModelName = "songyan_gram_12m.sygr",
                grammarStatusCode = ModelLoadStatus.UNREADABLE.code,
                updatedAtEpochMs = 1_700_000_000_000L,
            )
        val decoded = ModelRuntimeReceipt.decode(receipt.encode())
        assertEquals(receipt, decoded)
        assertEquals(ModelLoadStatus.CORRUPT_OR_INCOMPATIBLE, decoded!!.primaryFailureStatus)

        val grammarOnlyFailure =
            receipt.copy(
                neuralStatusCode = ModelLoadStatus.OK.code,
                grammarStatusCode = ModelLoadStatus.CORRUPT_OR_INCOMPATIBLE.code,
            )
        assertEquals(ModelLoadStatus.CORRUPT_OR_INCOMPATIBLE, grammarOnlyFailure.primaryFailureStatus)

        val healthy =
            receipt.copy(
                neuralStatusCode = ModelLoadStatus.OK.code,
                grammarStatusCode = ModelLoadStatus.OK.code,
            )
        assertNull(healthy.primaryFailureStatus)

        assertNull(ModelRuntimeReceipt.decode(null))
        assertNull(ModelRuntimeReceipt.decode("   "))
        assertNull(ModelRuntimeReceipt.decode("{not-json"))
    }
}
