package dev.avijit.orbit.server

import dev.avijit.orbit.server.content.ContentStore
import dev.avijit.orbit.server.content.TestPacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class ContentCliTest {
    private fun cli(home: java.nio.file.Path, vararg args: String): Pair<Int, String> {
        val buf = ByteArrayOutputStream()
        val code = PrintStream(buf, true).use { Cli(home, it, it).run(args.toList()) }
        return code to buf.toString()
    }

    @Test fun importsIntoTheDataDirectory(): Unit = withTempDir { dir ->
        val home = dir.resolve("home")
        val (code, out) = cli(home, "content", "import", TestPacks.write(dir.resolve("p"), 2).toString())
        assertEquals(out, 0, code)
        assertTrue(out, "Content pack v2" in out)
        assertEquals(2, ContentStore(home.resolve("content")).current()!!.version)

        val (again, againOut) = cli(home, "content", "import", TestPacks.write(dir.resolve("p2"), 2).toString())
        assertEquals(againOut, 1, again)
        assertTrue(againOut, "--force" in againOut)
        assertEquals(0, cli(home, "content", "import", dir.resolve("p2").toString(), "--force").first)
    }

    @Test fun usageErrors(): Unit = withTempDir { dir ->
        assertEquals(2, cli(dir, "content").first)
        assertEquals(2, cli(dir, "content", "import").first)
        assertEquals(2, cli(dir, "content", "nope").first)
        assertNotEquals(0, cli(dir, "content", "import", dir.resolve("missing").toString()).first)
    }
}
