package app.songyan.ime.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLoadStatusTest {
    @Test
    fun mapsNativeCodesIntoTwoOutcomesAndSuccess() {
        assertNull(ModelLoadFailure.fromNativeCode(0))
        assertEquals(ModelLoadFailure.RETRYABLE, ModelLoadFailure.fromNativeCode(1))
        assertEquals(ModelLoadFailure.DAMAGED, ModelLoadFailure.fromNativeCode(2))
        assertEquals(ModelLoadFailure.RETRYABLE, ModelLoadFailure.fromNativeCode(3))
        assertEquals(ModelLoadFailure.RETRYABLE, ModelLoadFailure.fromNativeCode(99))
        assertEquals(ModelLoadFailure.RETRYABLE, ModelLoadFailure.fromNativeCode(-1))
        assertEquals(2, ModelLoadFailure.entries.size)
    }

    @Test
    fun runtimeReceiptRoundTripsSeparateNeuralAndGrammarSlots() {
        assertTrue(ModelRuntimeReceipt().isEmpty)

        val both =
            ModelRuntimeReceipt(
                neural = ModelFailureEntry(file = "songyan_lm_30m.sylm", outcome = ModelLoadFailure.DAMAGED),
                grammar = ModelFailureEntry(file = "songyan_gram_12m.sygr", outcome = ModelLoadFailure.RETRYABLE),
            )
        assertFalse(both.isEmpty)
        assertEquals(both, ModelRuntimeReceipt.decode(both.encode()))

        val grammarOnly =
            ModelRuntimeReceipt(
                grammar = ModelFailureEntry(file = "custom.sygr", outcome = ModelLoadFailure.DAMAGED),
            )
        assertFalse(grammarOnly.isEmpty)
        assertEquals(grammarOnly, ModelRuntimeReceipt.decode(grammarOnly.encode()))

        assertNull(ModelRuntimeReceipt.decode(null))
        assertNull(ModelRuntimeReceipt.decode("   "))
        assertNull(ModelRuntimeReceipt.decode("{not-json"))
    }
}
