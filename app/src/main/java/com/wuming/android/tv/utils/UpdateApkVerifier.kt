package com.wuming.android.tv.utils

import com.wuming.android.tv.App
import com.wuming.tv.core.design.update.UpdateArtifact
import com.wuming.tv.engine.bridge.ApkUpdateVerifier
import java.io.File

/** Player port for the shared Android APK verification boundary. */
object UpdateApkVerifier {
    @JvmStatic
    @Throws(Exception::class)
    fun verify(file: File, artifact: UpdateArtifact) = ApkUpdateVerifier.verify(App.get(), file,
        artifact.packageName, artifact.code, artifact.sha256, artifact.certificateSha256)
}
