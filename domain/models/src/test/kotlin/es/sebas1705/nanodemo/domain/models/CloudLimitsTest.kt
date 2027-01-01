package es.sebas1705.nanodemo.domain.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudLimitsTest {
    @Test
    fun `even the tightest answer limit leaves room for reasoning`() {
        assertEquals(8 + CLOUD_REASONING_HEADROOM, cloudOutputLimit(8))
    }

    @Test
    fun `no limit stays no limit`() {
        assertNull(cloudOutputLimit(null))
    }
}
