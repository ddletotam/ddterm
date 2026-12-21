package ru.letotam.ddterm.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TemplatesTest {
    @Test fun varsAndFill() {
        val t = "journalctl -u {{unit}} -n {{ lines }} | grep {{unit}}; echo {{}} \${HOME}"
        assertEquals(listOf("unit", "lines"), Templates.vars(t))
        assertEquals(
            "journalctl -u nginx -n 50 | grep nginx; echo {{}} \${HOME}",
            Templates.fill(t, mapOf("unit" to "nginx", "lines" to "50")),
        )
    }
}
