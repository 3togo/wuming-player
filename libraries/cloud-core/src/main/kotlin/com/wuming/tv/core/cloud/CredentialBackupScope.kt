package com.wuming.tv.core.cloud

enum class CredentialBackupScope(private val fileLabel: String) {
    APP_ACCOUNTS("app-accounts"),
    AI_DRAMA_QR("ai-drama-qr");

    fun select(values: Map<String, String>): Map<String, String> = values.filterKeys { key ->
        (key == AiDramaQrBackup.KEY) == (this == AI_DRAMA_QR)
    }

    fun suggestFilename(): String =
        CredentialBackupFiles.suggestFilename().replace("-credentials-", "-$fileLabel-credentials-")
}
