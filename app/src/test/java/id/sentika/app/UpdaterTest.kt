package id.sentika.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test
    fun `banding semver numerik bukan string`() {
        assertTrue(compareSemVer("1.10.0", "1.9.0") > 0)
        assertTrue(compareSemVer("v1.0.1", "1.0.0") > 0)
        assertTrue(compareSemVer("1.0.0", "1.0.0") == 0)
        assertTrue(compareSemVer("0.9.9", "1.0.0") < 0)
        assertEquals(0, compareSemVer("v2.0", "2.0.0"))
    }
}
