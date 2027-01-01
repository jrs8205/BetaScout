package org.jarsi.betascout.data.betadb

import org.jarsi.betascout.domain.*
import org.junit.Assert.*
import org.junit.Test

class SlimCatalogTest {
    private fun read(rows: String, columns: String = "\"packageName\"") =
        SlimCatalog.parse("""{"version":3,"generatedAt":42,"columns":[$columns],"programs":[$rows]}""", BetaSource.REMOTE)

    @Test fun reorderedAndOptionalCells() {
        val c = read("""[null,1,"org.A_b2","Studio",0,15,12,"Title"],[false,2,"com.other"]""",
            """"free","more","packageName","developer","reports","verifiedDay","addedDay","name"""")!!
        assertEquals(42L, c.generatedAt)
        assertEquals("Title", c.programs.first().appName)
        assertEquals("com.other", c.programs.last().appName)
        assertEquals(CatalogDetails(12, 0, "Studio", 15, null), c.details["org.A_b2"])
        assertEquals(false, c.details["com.other"]!!.free)
        assertEquals(BetaProgramInfo("com.other", "com.other", source = BetaSource.REMOTE), c.programs.last())
        assertNull(c.details["com.other"]!!.reports)
    }

    @Test fun keepOnlyUsablePackages() {
        val c = read("""[],[null],[9],["bad"],["a.b&c"],["good.one"]""")!!
        assertEquals("good.one", c.programs.single().packageName)
        assertEquals(CatalogDetails(), c.details["good.one"])
    }

    @Test fun oddRowsAreSkippedAndFirstPackageWins() {
        val c = read("""null,{},9,["good.one",1],["good.one",9],false,["good.two",2]""",
            """"packageName","reports"""")!!
        assertEquals(listOf("good.one", "good.two"), c.programs.map { it.packageName })
        assertEquals(1L, c.details.getValue("good.one").reports)
        assertNull(read("null,{},false"))
    }

    @Test fun rejectAmbiguousOrEmptyDocuments() {
        val row = """["good.one"]"""
        assertNull(read(""))
        assertNull(read("""["bad"]"""))
        assertNull(read(row, "\"name\""))
        assertNull(read(row, "\"packageName\",\"packageName\""))
        listOf("broken", "{}", "[]", """{"version":2,"programs":[{"packageName":"good.one"}]}""",
            """{"version":3,"columns":["packageName"],"programs":[$row]}""",
            """{"version":3,"generatedAt":-1,"columns":["packageName"],"programs":[$row]}""",
            "[".repeat(5000)).forEach { assertNull(SlimCatalog.parse(it, BetaSource.REMOTE)) }
    }
}
