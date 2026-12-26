package com.wuming.tv.engine.bridge

import android.content.Context
import android.content.pm.PackageManager
import com.wuming.tv.core.base.Digests
import java.io.File
import java.io.IOException
import java.util.Arrays

/** Shared Android boundary for both player APKs and decrypted companion APKs. */
object ApkUpdateVerifier {
    @JvmStatic
    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, packageName: String, code: Int, sha256: String, certificate: String) {
        if (file.inputStream().use { Digests.sha256Hex(it) } != sha256) throw IOException("APK checksum mismatch")
        verifyIdentity(context, file, packageName, code, certificate)
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    fun verifyIdentity(context: Context, file: File, packageName: String, code: Int, certificate: String) {
        val manager = context.packageManager
        val incoming = manager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
        val installed = manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        if (incoming == null || packageName != context.packageName || incoming.packageName != packageName ||
            incoming.versionCode != code || incoming.versionCode <= installed.versionCode) {
            throw IOException("APK package or version mismatch")
        }
        val signatures = incoming.signatures
        if (signatures == null || signatures.size != 1 || !Arrays.equals(signatures, installed.signatures) ||
            Digests.sha256Hex(signatures[0].toByteArray()) != certificate) {
            throw IOException("APK signing certificate mismatch")
        }
    }
}
