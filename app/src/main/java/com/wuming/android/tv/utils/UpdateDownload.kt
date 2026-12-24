package com.wuming.android.tv.utils

import com.wuming.android.tv.App
import com.wuming.tv.core.design.update.UpdateArtifact
import okhttp3.Call
import java.io.File
import java.net.URI

/** One attempt chain. Every mirror must pass the same APK verifier. */
class UpdateDownload @JvmOverloads constructor(
    private val artifact: UpdateArtifact,
    private val file: File,
    private val calls: Call.Factory = UpdateClient.apkHttp,
) {
    private val pending = ArrayDeque<String>()
    private var current: Download? = null
    private var callback: Download.Callback? = null
    private var generation = 0
    private var progress = 0
    private var speedCheck: Runnable? = null

    @Synchronized fun start(target: Download.Callback) {
        cancel()
        callback = target
        pending.addAll(artifact.urls)
        attempt("No update download mirrors")
    }

    @Synchronized fun cancel() {
        generation++
        callback = null
        pending.clear()
        stopSpeedCheck()
        current?.cancel()
        current = null
    }

    private fun attempt(lastError: String) {
        val target = callback ?: return
        stopSpeedCheck()
        val run = ++generation
        val url = pending.removeFirstOrNull()
        if (url == null) {
            cancel()
            target.error(lastError)
            return
        }
        val host = URI(url).host
        AppLog.d("UpdateDownload", "Attempt ${artifact.urls.size - pending.size}/${artifact.urls.size}: $host, version=${artifact.code}")
        progress = 0
        target.progress(0)
        // Progress callbacks can cancel the transfer before the call starts.
        if (run != generation) return
        current = Download.create(url, file, calls).also { download ->
            download.start(object : Download.Callback {
                override fun progress(value: Int) = deliverProgress(run, value)
                override fun error(message: String) = failed(run, url, message)
                override fun success(result: File) {
                    Task.largeExecutor().execute {
                        try {
                            UpdateApkVerifier.verify(result, artifact)
                            App.post { completed(run, url, result) }
                        } catch (error: Exception) {
                            App.post { failed(run, url, error.message ?: "APK verification failed") }
                        }
                    }
                }
            })
        }
        if (host == "github.com") pending.firstOrNull { URI(it).host == "gitee.com" }?.let { gitee ->
            watchSpeed(run, gitee)
        }
    }

    private fun watchSpeed(run: Int, gitee: String) {
        val checkpoint = progress
        val watch = Runnable { checkSpeed(run, gitee, checkpoint) }
        speedCheck = watch
        App.post(watch, SPEED_CHECK_MS)
    }

    @Synchronized private fun checkSpeed(run: Int, gitee: String, checkpoint: Int) {
        if (run != generation || progress >= 100) return
        // A responsive but trickling connection may never hit the socket timeout.
        if (progress - checkpoint >= MINIMUM_PROGRESS || (progress >= 90 && progress > checkpoint)) {
            watchSpeed(run, gitee)
            return
        }
        pending.remove(gitee)
        pending.addFirst(gitee)
        current?.cancel()
        AppLog.d("UpdateDownload", "Slow GitHub download, trying Gitee: version=${artifact.code}")
        attempt("Update download was too slow")
    }

    private fun stopSpeedCheck() {
        speedCheck?.let { App.removeCallbacks(it) }
        speedCheck = null
    }

    @Synchronized private fun deliverProgress(run: Int, value: Int) {
        if (run != generation) return
        progress = value
        if (progress >= 100) stopSpeedCheck()
        callback?.progress(value)
    }

    @Synchronized private fun failed(run: Int, url: String, message: String) {
        if (run != generation || callback == null) return
        AppLog.w("UpdateDownload", "Mirror failed: ${URI(url).host}: $message")
        attempt(message)
    }

    @Synchronized private fun completed(run: Int, url: String, result: File) {
        if (run != generation || callback == null) return
        val target = callback
        callback = null
        current = null
        stopSpeedCheck()
        UpdateClient.remember(url)
        AppLog.d("UpdateDownload", "Verified: ${URI(url).host}, version=${artifact.code}")
        target?.success(result)
    }

    private companion object {
        const val SPEED_CHECK_MS = 45_000L
        // Allow some startup and rate variation before abandoning a mirror.
        const val MINIMUM_PROGRESS = 10
    }
}
