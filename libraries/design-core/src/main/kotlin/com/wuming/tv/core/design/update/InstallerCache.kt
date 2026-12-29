package com.wuming.tv.core.design.update

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Only completed player installers use this versioned name in the app cache. */
object InstallerCache {
    private const val PREFIX = "update-"
    private val installer = Regex("""$PREFIX([1-9][0-9]*)-[0-9a-fA-F]{64}\.apk""")

    @JvmStatic fun fileName(code: Int, sha256: String) = "$PREFIX$code-$sha256.apk"

    fun version(name: String): Int? = installer.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()

    // Newer APKs may still be open in Android's installer or waiting for confirmation.
    @JvmStatic fun removeInstalled(cache: File, installedCode: Int) {
        val files = try { cache.listFiles() } catch (_: SecurityException) { null } ?: return
        for (file in files) {
            val code = version(file.name) ?: continue
            if (code > installedCode) continue
            try {
                if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
            } catch (_: SecurityException) {
                // Best effort. A later startup can retry this file.
            }
        }
    }
}
