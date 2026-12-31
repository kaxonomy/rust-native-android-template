package dev.rustnative.platform

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecureStoreTest {
    @Test
    fun encryptedRecordSurvivesReopenAndDelete() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "synthetic-" + UUID.randomUUID()
        val value = byteArrayOf(0, 1, 2, -1)
        val store = SecureStore(context)
        val missing = Outcome.Failed(Failure.Missing)
        assertEquals(missing, store.get(name))
        try {
            assertEquals(Outcome.Done, store.put(name, value))
            assertArrayEquals(value, (SecureStore(context).get(name) as Outcome.Bytes).value)
            assertEquals(Outcome.Done, store.put(name, value.reversedArray()))
            assertArrayEquals(value.reversedArray(), (store.get(name) as Outcome.Bytes).value)
        } finally {
            store.delete(name)
        }
        assertEquals(missing, store.get(name))
    }
}
