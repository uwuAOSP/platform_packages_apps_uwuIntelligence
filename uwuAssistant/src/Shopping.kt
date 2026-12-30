/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.Intent
import android.net.Uri
import java.math.BigDecimal
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import javax.net.ssl.HttpsURLConnection
import org.jsoup.Jsoup

internal data class Offer(val id: String, val title: String, val cents: Long) {
    init {
        require(id.matches(Regex("[1-9][0-9]{4,15}")) && cents in 1..999999999)
    }

    val price
        get() = "¥" + BigDecimal.valueOf(cents, 2).toPlainString()

    val url
        get() = "https://product.dangdang.com/$id.html"

    fun open() =
        Command(commandLabel(R.string.shopping_open, title)) {
            it.startTaskActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            )
        }
}

internal data class Shopping(val query: String) {
    init {
        require(
            query.length in 1..60 &&
                query.any { it.isLetterOrDigit() } &&
                query.none {
                    it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
                } &&
                charset("GB18030").newEncoder().canEncode(query)
        )
    }

    val endpoint
        get() = "https://search.dangdang.com/?key=" + URLEncoder.encode(query, "GB18030")

    private fun normalized(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()

    private val terms = normalized(query).trim().split(Regex("\\s+"))
    // A short numeric model or size must not match a longer one (500ml vs 1500ml).
    private val filters =
        terms.map { term ->
            val left =
                when {
                    term.first().isDigit() -> "(?<![0-9.])"
                    term.first() in 'a'..'z' -> "(?<![a-z0-9])"
                    else -> ""
                }
            val right =
                when {
                    term.last().isDigit() -> "(?![0-9]|[.][0-9])"
                    term.last() in 'a'..'z' -> "(?![a-z0-9])"
                    else -> ""
                }
            Regex(left + Regex.escape(term) + right)
        }
    private val pricePattern = Regex("[¥￥]([0-9]{1,7}(?:[.][0-9]{1,2})?)")
    private val excluded = Regex("缺货|到货通知|预售|售罄|无货|暂不销售|二手|电子书|样品|定金|订金|租赁|盲盒|随机发")

    fun parse(html: String): List<Offer> {
        val page = Jsoup.parse(html)
        val catalog =
            page.getElementById("search_nature_rg")
                ?: throw AppError(assistantText(R.string.shopping_invalid))
        val offers =
            catalog.select("li[id^=p]").take(100).mapNotNull { row ->
                val id = row.id().removePrefix("p")
                if (!id.matches(Regex("[1-9][0-9]{4,15}"))) return@mapNotNull null
                val link =
                    row.select("p.name a[name=itemlist-title]").singleOrNull()
                        ?: return@mapNotNull null
                if (link.attr("href").removePrefix("https:") != "//product.dangdang.com/$id.html")
                    return@mapNotNull null
                // An ordinary buy link to the detail page requires choosing another variant.
                val buy =
                    row.select("a.search_btn_cart[name=Buy]").singleOrNull()
                        ?: return@mapNotNull null
                if (buy.attr("href") != "javascript:AddToShoppingCart($id)") return@mapNotNull null
                val title = link.text().trim()
                if (
                    title.length !in 1..200 ||
                        title.any {
                            Character.getType(it) == Character.FORMAT.toInt() || it == '\uFFFD'
                        } ||
                        excluded.containsMatchIn(title) ||
                        excluded.containsMatchIn(row.select(".lable_label, .shop_button").text())
                )
                    return@mapNotNull null
                val searchable = normalized(title)
                if (!filters.all { it.containsMatchIn(searchable) }) return@mapNotNull null
                val price =
                    row.select("p.price span.search_now_price").singleOrNull()?.text()
                        ?: return@mapNotNull null
                val value =
                    pricePattern.matchEntire(price)?.groupValues?.get(1) ?: return@mapNotNull null
                val cents = BigDecimal(value).movePointRight(2).longValueExact()
                if (cents <= 0) return@mapNotNull null
                Offer(id, title, cents)
            }
        return offers
            .groupBy { it.id }
            .values
            .mapNotNull { it.distinct().singleOrNull() }
            .sortedBy { it.cents }
    }

    fun lookup(call: RequestCall): List<Offer> {
        val conn = URI(endpoint).toURL().openConnection() as HttpsURLConnection
        try {
            call.attach(conn)
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "uwuAssistant/1.0")
            if (conn.responseCode != 200)
                throw AppError(assistantText(R.string.shopping_unavailable))
            val bytes =
                conn.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        call.checkActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        require(output.size() + n <= 2097152)
                        output.write(buf, 0, n)
                    }
                    output.toByteArray()
                }
            val header = String(bytes, 0, minOf(4096, bytes.size), Charsets.ISO_8859_1)
            val encoding =
                if (Regex("charset=[\"']?utf-8", RegexOption.IGNORE_CASE).containsMatchIn(header))
                    Charsets.UTF_8
                else charset("GB18030")
            call.checkActive()
            return parse(String(bytes, encoding))
        } finally {
            conn.disconnect()
        }
    }

    fun summary(results: List<Offer>): String {
        val first = results.firstOrNull() ?: return assistantText(R.string.shopping_empty, query)
        val ties = results.count { it.cents == first.cents }
        val comparison =
            when {
                results.size == 1 -> assistantText(R.string.shopping_single, first.price)
                ties > 1 -> assistantText(R.string.shopping_tied, results.size, ties, first.price)
                else -> assistantText(R.string.shopping_lowest, results.size, first.price)
            }
        val preview = first.title.take(28) + if (first.title.length > 28) "…" else ""
        return assistantText(R.string.shopping_summary, query, comparison, preview)
    }
}
