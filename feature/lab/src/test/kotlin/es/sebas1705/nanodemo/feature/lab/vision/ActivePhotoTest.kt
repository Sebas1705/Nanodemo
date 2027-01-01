package es.sebas1705.nanodemo.feature.lab.vision

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivePhotoTest {
    private val loads = mutableMapOf<String, CompletableDeferred<String>>()
    private val released = mutableListOf<String?>()
    private val photo = ActivePhoto<String, String>(
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        load = { loads.getOrPut(it) { CompletableDeferred() }.await() },
        release = { released += it },
    )

    private fun finish(name: String) {
        loads.getValue(name).complete(name)
    }

    private fun show(name: String) {
        photo.pick(name)
        finish(name)
    }

    @Test
    fun `the previous photo is dropped while the next one loads`() {
        show("first")
        assertEquals("first", photo.frame.value)
        photo.pick("second")
        assertNull(photo.frame.value)
        assertTrue(photo.loading.value)
        assertNull(released.last())
        finish("second")
        assertEquals("second", photo.frame.value)
        assertEquals("second", released.last())
        assertFalse(photo.loading.value)
    }

    @Test
    fun `a failed load leaves no photo and the next pick clears the error`() {
        show("first")
        photo.pick("broken")
        loads.getValue("broken").completeExceptionally(IllegalStateException("not an image"))
        assertNull(photo.frame.value)
        assertTrue(photo.failed.value)
        assertFalse(photo.loading.value)
        photo.pick("second")
        assertFalse(photo.failed.value)
    }

    @Test
    fun `only the latest pick becomes active`() {
        photo.pick("slow")
        photo.pick("fast")
        assertTrue(photo.loading.value)
        finish("slow")
        assertNull(photo.frame.value)
        assertTrue(photo.loading.value)
        finish("fast")
        assertEquals("fast", photo.frame.value)
        assertFalse(photo.loading.value)
    }
}
