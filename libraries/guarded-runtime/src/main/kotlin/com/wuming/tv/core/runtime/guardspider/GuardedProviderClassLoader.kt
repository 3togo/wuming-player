package com.wuming.tv.core.runtime.guardspider

import java.net.URL
import java.net.URLClassLoader
import java.security.CodeSource
import java.security.cert.Certificate
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FrameNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.TableSwitchInsnNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.MethodInsnNode

/** Repairs converted JVM metadata and adapts provider requests without changing the approved JAR. */
class GuardedProviderClassLoader(urls: Array<URL?>, parent: ClassLoader) : URLClassLoader(urls, parent) {
    override fun findClass(name: String): Class<*> {
        val resource = findResource(name.replace('.', '/') + ".class") ?: throw ClassNotFoundException(name)
        val bytes = resource.openStream().use { it.readNBytes(MAX_CLASS_BYTES + 1) }
        require(bytes.size <= MAX_CLASS_BYTES) { "Provider class exceeds size limit" }
        val node = ClassNode()
        ClassReader(bytes).accept(node, 0)
        var changed = Dex2JarShortArrayRepair.apply(node)
        node.methods.forEach { method ->
            method.instructions.toArray().filterIsInstance<MethodInsnNode>().forEach { call ->
                val pair = call.owner in BUILDERS && call.name in HEADER_SETTERS &&
                    call.desc == "(Ljava/lang/String;Ljava/lang/String;)L${call.owner};"
                val map = call.owner in HEADERS && call.name in setOf("of", "-deprecated_of") &&
                    call.desc == "(Ljava/util/Map;)Lokhttp3/Headers;"
                if (pair || map) {
                    method.instructions.insertBefore(call, InsnList().apply {
                        if (pair) {
                            add(InsnNode(Opcodes.DUP2))
                            add(MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "value",
                                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", false))
                            add(InsnNode(Opcodes.SWAP))
                            add(InsnNode(Opcodes.POP))
                        } else {
                            add(MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "values",
                                "(Ljava/util/Map;)Ljava/util/Map;", false))
                        }
                    })
                    changed = true
                }
            }
        }
        // dex2jar can emit Java 7+ classes with exception handlers/branches but no frames.
        // Repair at loading time so previously prepared, hash-pinned JARs also remain usable.
        val missingFrames = node.version >= Opcodes.V1_7 && node.methods.any { method ->
            val instructions = method.instructions.toArray()
            instructions.none { it is FrameNode } && (method.tryCatchBlocks.isNotEmpty() ||
                instructions.any { it is JumpInsnNode || it is LookupSwitchInsnNode || it is TableSwitchInsnNode })
        }
        val adapted = if (missingFrames) {
            // ASM resolves type hierarchies without initializing classes. Use an independent
            // loader to avoid defining this same provider recursively during frame calculation.
            URLClassLoader(getURLs(), parent).use { hierarchy ->
                object : ClassWriter(COMPUTE_FRAMES) {
                    override fun getClassLoader(): ClassLoader = hierarchy
                }.also(node::accept).toByteArray()
            }
        } else if (changed) ClassWriter(ClassWriter.COMPUTE_MAXS).also(node::accept).toByteArray() else bytes
        return defineClass(name, adapted, 0, adapted.size, CodeSource(getURLs().first(), null as Array<Certificate>?))
    }

    private companion object {
        const val MAX_CLASS_BYTES = 16 * 1024 * 1024
        const val BRIDGE = "com/wuming/tv/core/base/ProviderHttpHeaders"
        val BUILDERS = setOf("okhttp3/Request${'$'}Builder", "okhttp3/Headers${'$'}Builder")
        val HEADERS = setOf("okhttp3/Headers", "okhttp3/Headers${'$'}Companion")
        val HEADER_SETTERS = setOf("header", "addHeader", "add", "set")
    }
}
