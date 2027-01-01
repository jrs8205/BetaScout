package org.jarsi.betascout

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.jarsi.betascout.data.betadb.*
import org.jarsi.betascout.data.scrape.HttpTestingPageSource
import org.jarsi.betascout.domain.PlaySession
import org.jarsi.betascout.testutil.*
import org.junit.Assert.*
import org.junit.Test

class CatalogLogsTest {
    private val secret = "private.example/SID=fixture"
    private fun fail(): Nothing = throw IOException(secret, IOException("disk I/O error: $secret"))

    @Test fun fileErrorsKeepOnlyTheSafeCause() = runTest {
        val lines = mutableListOf<String>()
        val dir = java.io.File(".")
        val store = CatalogFiles(dir, dir, write = { _, _ -> fail() }, remove = { fail() },
            read = { _, _ -> fail() }, log = { lines.add(it) })
        store.readState()
        store.record("pending")
        store.publish("cache")
        assertEquals(4, lines.size)
        lines.forEach { assertTrue(it.endsWith("IOException: disk I/O error") && secret !in it) }
    }

    @Test fun testingPageNeverPrintsLocationOrFailureText() = runTest {
        val lines = mutableListOf<String>()
        val session = PlaySession("", "fixture")
        val server = TinyHttpServer()
        server.start()
        try {
            val source = HttpTestingPageSource(urlFor = {
                if (it == "fail") fail()
                "http://127.0.0.1:${server.port}/$secret"
            }, log = { lines.add(it) })
            source.fetch("fail", session)
            source.fetch("ok", session)
            server.handler = { Reply(302, headers = mapOf("Location" to "https://$secret")) }
            source.fetch("redirect", session)
            assertEquals(3, lines.size)
            assertTrue(lines[0].endsWith("IOException: disk I/O error"))
            assertTrue("200" in lines[1] && "refused" in lines[2])
            assertTrue(lines.none { secret in it })
        } finally { server.stop() }
    }
}
