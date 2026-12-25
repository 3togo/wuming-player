package com.wuming.tv.core.libvio

import com.wuming.tv.core.catalog.CatalogEpisode
import com.wuming.tv.core.catalog.CatalogLine
import com.wuming.tv.core.cloud.CloudProtocol
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** Libvio publishes Quark shares separately from its direct player links. */
object LibvioQuarkShare {
    private const val LINE = "夸克"
    private const val HOST = "pan.quark.cn"
    private const val MAX_ENCODED_LINK_LENGTH = 4096
    private val episodeCountSuffix = Regex("\\|\\|[0-9]+$")

    internal fun lines(document: Document, title: String): List<CatalogLine> {
        val links = document.select(".netdisk-row--quark a.js-netdisk-link").mapNotNull(::shareLink).distinct()
        if (links.isEmpty()) return emptyList()
        val episodes = links.mapIndexed { index, link ->
            val name = if (links.size == 1) title else "$title (${index + 1})"
            CatalogEpisode(name, link)
        }
        return listOf(CatalogLine(LINE, LINE, episodes))
    }

    @JvmStatic fun playbackUrl(flag: String, id: String): String? =
        if (flag == LINE) canonicalShare(id) else null

    private fun shareLink(link: Element): String? {
        val encoded = link.attr("data-u")
        val decoded = if (encoded.isBlank()) link.attr("href") else {
            if (encoded.length > MAX_ENCODED_LINK_LENGTH) return null
            runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }.getOrNull() ?: return null
        }
        val share = decoded.trim().replace(episodeCountSuffix, "")
        val url = share.substringBefore('|').trim()
        val canonical = canonicalShare(url) ?: return null
        val passcode = share.substringAfter('|', "").trim()
        if (passcode.isEmpty()) return canonical
        val withPasscode = canonical.toHttpUrl().newBuilder().setQueryParameter("pwd", passcode).build().toString()
        return canonicalShare(withPasscode)
    }

    private fun canonicalShare(url: String): String? {
        val canonical = CloudProtocol.canonicalShareUrl(url, HOST) ?: return null
        return runCatching { CloudProtocol.shareUrlWithPasscode(canonical, url, "Quark") }.getOrNull()
    }
}
