package ru.letotam.ddterm.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SshConfigTest {
    private val sample = """
        # комментарий
        Host web
            HostName web.example.org
            User deploy
            IdentityFile ~/.ssh/id_ed25519

        Host db db-replica
          HostName=%h.internal.example.org
          Port 2200
          ProxyJump bastion

        Host *.example.org !secret.example.org
            User ops

        Host "with space"
            HostName 192.0.2.10

        Match host foo
            User nobody

        Include ~/.ssh/config.d/*

        Host *
            User root
            Port 22
            ForwardAgent no
            IdentityFile ~/.ssh/id_rsa
    """.trimIndent()

    private val r = SshConfig.parse(sample)
    private fun e(a: String) = r.entries.single { it.alias == a }

    @Test fun aliasesWithoutPatterns() {
        assertEquals(listOf("web", "db", "db-replica", "with space"), r.entries.map { it.alias })
    }

    @Test fun firstValueWins() {
        val w = e("web")
        assertEquals("web.example.org", w.host)
        assertEquals("deploy", w.user)
        assertEquals(22, w.port)
        assertEquals(listOf("~/.ssh/id_ed25519", "~/.ssh/id_rsa"), w.identityFiles)
        assertEquals("id_ed25519", w.identityName)
        assertTrue(w.unsupported.isEmpty())
    }

    @Test fun percentHAndDefaults() {
        val d = e("db-replica")
        assertEquals("db-replica.internal.example.org", d.host)
        assertEquals(2200, d.port)
        assertEquals("root", d.user)
        assertEquals(listOf("ProxyJump"), d.unsupported)
    }

    @Test fun quotedHostAndNotes() {
        assertEquals("192.0.2.10", e("with space").host)
        assertTrue(r.notes.any { it.contains("Match") })
        assertTrue(r.notes.any { it.contains("Include") })
    }

    @Test fun negation() {
        assertTrue(SshConfig.matches("a.example.org", listOf("*.example.org", "!secret.example.org")))
        assertFalse(SshConfig.matches("secret.example.org", listOf("*.example.org", "!secret.example.org")))
    }

    @Test fun noUserAnywhere() {
        val x = SshConfig.parse("Host x\n  HostName 198.51.100.1\n").entries.single()
        assertEquals(null, x.user)
        assertEquals("198.51.100.1", x.host)
    }
}
