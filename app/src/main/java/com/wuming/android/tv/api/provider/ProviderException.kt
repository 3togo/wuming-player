package com.wuming.android.tv.api.provider

class ProviderException : Exception {
    internal constructor(message: String) : super(message)
    internal constructor(message: String, cause: Throwable) : super(message, cause)

    companion object {
        @JvmStatic fun isEmptyEpisodeList(error: Throwable): Boolean =
            error.message?.removePrefix(ProviderProtocol.ERROR_MESSAGE_PREFIX) == "分集为空"
    }
}
