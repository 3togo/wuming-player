package com.wuming.tv.core.runtime.guardspider

import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import org.junit.Assert.*
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter

class GuardedProviderFramesTest {
    @Test fun repairsMissingBranchAndHandlerFramesWithoutChangingTheApprovedClass() = fixture { root ->
        val original = Files.readAllBytes(root.resolve("FrameFixture.class"))
        URLClassLoader(arrayOf(root.toUri().toURL()), javaClass.classLoader).use { loader ->
            assertThrows(VerifyError::class.java) { loader.loadClass("FrameFixture").getDeclaredMethods() }
        }
        GuardedProviderClassLoader(arrayOf(root.toUri().toURL()), javaClass.classLoader).use { loader ->
            val type = loader.loadClass("FrameFixture")
            assertEquals(7, type.getMethod("recover", Boolean::class.javaPrimitiveType).invoke(null, false))
            assertEquals(9, type.getMethod("recover", Boolean::class.javaPrimitiveType).invoke(null, true))
        }
        assertArrayEquals(original, Files.readAllBytes(root.resolve("FrameFixture.class")))
    }

    @Test fun resolvesProviderAndSelfHierarchyWithoutInitializingUnusedBranches() = fixture { root ->
        System.clearProperty("wuming.frame.fixture.initialized")
        try {
            GuardedProviderClassLoader(arrayOf(root.toUri().toURL()), javaClass.classLoader).use { loader ->
                val type = loader.loadClass("FrameFixture")
                val value = type.getMethod("choose", Boolean::class.javaPrimitiveType).invoke(null, true)
                assertEquals("Left", value.javaClass.simpleName)
                assertNull(System.getProperty("wuming.frame.fixture.initialized"))
                assertEquals("Child", type.getMethod("self", Boolean::class.javaPrimitiveType).invoke(null, false).javaClass.simpleName)
            }
        } finally { System.clearProperty("wuming.frame.fixture.initialized") }
    }

    private fun fixture(check: (Path) -> Unit) {
        val root = Files.createTempDirectory("provider-frames-")
        try {
            val source = root.resolve("FrameFixture.java")
            Files.writeString(source, """
                public class FrameFixture {
                    public static int recover(boolean fail) {
                        try { if (fail) throw new IllegalArgumentException(); return 7; }
                        catch (IllegalArgumentException error) { return 9; }
                    }
                    public static Base choose(boolean left) { return left ? new Left() : new Right(); }
                    public static FrameFixture self(boolean base) { return base ? new FrameFixture() : new Child(); }
                }
                class Base {}
                class Left extends Base {}
                class Right extends Base {
                    static { System.setProperty("wuming.frame.fixture.initialized", "true"); }
                }
                class Child extends FrameFixture {}
            """.trimIndent())
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "--release", "8", "-d", root.toString(), source.toString()))
            val target = root.resolve("FrameFixture.class")
            val writer = ClassWriter(0)
            ClassReader(Files.readAllBytes(target)).accept(writer, ClassReader.SKIP_FRAMES)
            Files.write(target, writer.toByteArray())
            check(root)
        } finally {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }
}
