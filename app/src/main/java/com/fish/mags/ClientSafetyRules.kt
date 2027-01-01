package com.fish.mags

/** Main-thread owned. A ticket owns every success/error/history/finally write. */
data class SearchTicket(
    val generation: Long, val id: Long, val query: String, val sort: String,
    val page: Int, val version: String?
)

data class SearchContext(
    val generation: Long, val ticketId: Long, val query: String,
    val sort: String, val page: Int, val version: String?
)

data class SearchPageEvidence(
    val ok: Boolean, val query: String?, val sort: String?, val page: Int,
    val total: Int?, val pages: Int?, val version: String?, val ids: List<String>?
)

class SearchSnapshotExpiredException : Exception("搜索快照已失效，请刷新后重新查询")

class SearchRequests {
    private var generation = 0L
    private var serial = 0L
    private var query = ""
    private var sort = ""
    private var page = 1
    private var version: String? = null
    private var active: SearchTicket? = null
    private var delivered = false
    private var successful = false
    private var historyDelivered = false
    private var snapshotTotal: Int? = null
    private var snapshotPages: Int? = null
    private val acceptedPages = mutableMapOf<Int, List<String>>()

    fun context() = SearchContext(generation, serial, query, sort, page, version)
    fun matches(expected: SearchContext) = context() == expected
    fun hasVersion() = !version.isNullOrBlank()

    fun begin(query: String, sort: String, page: Int = 1, restart: Boolean = true): SearchTicket? {
        if (query.isBlank() || page < 1) return null
        if (restart) {
            generation++
            this.query = query
            this.sort = sort
            version = null
            snapshotTotal = null
            snapshotPages = null
            acceptedPages.clear()
        } else if (query != this.query || sort != this.sort || !hasVersion()) return null
        this.page = page
        delivered = false
        successful = false
        historyDelivered = false
        return SearchTicket(generation, ++serial, query, sort, page, version).also { active = it }
    }

    fun isCurrent(ticket: SearchTicket): Boolean = active == ticket &&
        ticket.generation == generation && ticket.id == serial &&
        ticket.query == query && ticket.sort == sort && ticket.page == page &&
        (ticket.version == null || ticket.version == version)

    /** Consumes a response exactly once; never changes the snapshot on a bad version/page. */
    fun accept(ticket: SearchTicket, responsePage: Int, responseVersion: String?): Boolean {
        if (!isCurrent(ticket) || delivered || responsePage != ticket.page ||
            responseVersion.isNullOrBlank() ||
            (ticket.version != null && responseVersion != ticket.version)) return false
        version = responseVersion
        delivered = true
        successful = true
        return true
    }

    /** Validate the actual wire response, not just the locally attached ticket. */
    fun acceptResponse(ticket: SearchTicket, e: SearchPageEvidence): Boolean {
        if (!isCurrent(ticket) || !e.ok || e.query != ticket.query || e.sort != ticket.sort ||
            e.page != ticket.page) return false
        val total = e.total ?: return false
        val pages = e.pages ?: return false
        val ids = e.ids ?: return false
        val expectedPages = ((total.toLong() + 19L) / 20L).coerceAtLeast(1L)
        if (total < 0 || pages.toLong() != expectedPages || e.page !in 1..pages) return false
        val expectedSize = (total.toLong() - (e.page.toLong() - 1L) * 20L).coerceIn(0L, 20L)
        if (ids.size.toLong() != expectedSize || ids.any { it.isBlank() } ||
            ids.toSet().size != ids.size) return false
        if ((snapshotTotal != null && snapshotTotal != total) ||
            (snapshotPages != null && snapshotPages != pages)) return false
        val oldPage = acceptedPages[e.page]
        if (oldPage != null && oldPage != ids) return false
        val otherIds = acceptedPages.filterKeys { it != e.page }.values.flatten().toSet()
        if (ids.any { it in otherIds }) return false
        if (!accept(ticket, e.page, e.version)) return false
        snapshotTotal = total
        snapshotPages = pages
        acceptedPages[e.page] = ids.toList()
        return true
    }

    /** Keep the displayed page, but prevent any further continuation of a rejected snapshot. */
    fun expire(ticket: SearchTicket): Boolean {
        if (!isCurrent(ticket)) return false
        invalidate()
        return true
    }

    fun fail(ticket: SearchTicket): Boolean {
        if (!isCurrent(ticket) || delivered) return false
        delivered = true
        return true
    }

    fun acceptHistory(ticket: SearchTicket): Boolean {
        if (!isCurrent(ticket) || !successful || historyDelivered) return false
        historyDelivered = true
        return true
    }

    fun finish(ticket: SearchTicket): Boolean {
        if (!isCurrent(ticket)) return false
        active = null
        return true
    }

    fun invalidate() {
        generation++
        active = null
        version = null
        snapshotTotal = null
        snapshotPages = null
        acceptedPages.clear()
    }
}

/** Only explicitly read-only routes may be replayed at another endpoint. */
fun mayRetryAcrossEndpoints(path: String): Boolean = path.substringBefore('?') in setOf(
    "/api/search", "/api/hist", "/api/favs", "/api/chan", "/api/verify", "/api/pwd", "/api/srctest"
)

class WriteOutcomeUnknownException(cause: Throwable) :
    Exception("受理结果未知，请先查看云盘任务，确认后再决定是否重投", cause)

// JSON null sentinels and absent/non-numeric values are unknown, never zero.
fun nullableLongValue(value: Any?): Long? = (value as? Number)?.toLong()
fun nullableDoubleValue(value: Any?): Double? =
    (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

fun traversalIsComplete(state: String?, complete: Boolean?, lowerBound: Boolean?): Boolean =
    state == "COMPLETE" && complete == true && lowerBound == false

fun taskIsComplete(state: String?): Boolean = state == "COMPLETED"

data class VerificationEvidence(
    val ok: Boolean, val actual: Long?, val expected: Long?, val percent: Double?,
    val status: String, val scanComplete: Boolean, val taskSucceeded: Boolean,
    val actualFiles: Long?, val expectedFiles: Long?
)

data class VerificationDisplay(val percent: Int?, val matched: Boolean, val status: String)

fun verificationDisplay(e: VerificationEvidence): VerificationDisplay {
    val known = e.ok && e.actual != null && e.expected != null && e.expected > 0 &&
        e.actual >= 0 && e.scanComplete && e.taskSucceeded &&
        e.expectedFiles != null && e.expectedFiles > 0 && e.actualFiles != null && e.actualFiles >= 0
    if (!known) return VerificationDisplay(null, false, when {
        !e.ok -> "校验未完成"
        !e.taskSucceeded -> "任务状态未确认成功"
        !e.scanComplete -> "扫描未完成，暂不能核验"
        else -> "预期元数据未知，暂不能核验"
    })
    val raw = e.percent?.takeIf { it.isFinite() && it >= 0 }
    val matched = e.status == "META_MATCH" && e.actual == e.expected &&
        e.actualFiles == e.expectedFiles && raw == 100.0
    // Exact metadata, complete traversal AND confirmed successful tasks are mandatory.
    val percent = raw?.toInt()?.coerceIn(0, if (matched) 100 else 99)
    return VerificationDisplay(percent, matched, when {
        matched -> "大小及文件数匹配 ✓"
        e.status == "PARTIAL" -> "只下了一部分"
        e.status == "TRUNCATED" -> "扫描被截断，暂不能核验"
        e.status == "META_MATCH" -> "元数据尚未确认匹配"
        e.status == "MISMATCH" -> "元数据不匹配"
        else -> "核验结果未知"
    })
}

data class BatchCounts(
    val accepted: Int = 0, val failed: Int = 0, val unknown: Int = 0,
    val skipped: Int = 0, val limited: Int = 0
) {
    fun summary(): String = "受理 $accepted · 失败 $failed · 未知 $unknown · 跳过 $skipped · 超限 $limited" +
        if (accepted > 0) "（受理不代表下载完成）" else ""
}

/** Incomplete/legacy responses must not silently report zero unknown outcomes. */
fun batchCountsFromRows(statuses: List<String>, requested: Int): BatchCounts {
    if (requested < 0) return BatchCounts()
    if (statuses.size > requested) return BatchCounts(unknown = requested)
    val normalized = statuses.map { it.uppercase() }
    val grouped = normalized.groupingBy { it }.eachCount()
    val known = setOf("ACCEPTED", "FAILED", "UNKNOWN", "SKIPPED", "LIMITED")
    return BatchCounts(
        accepted = grouped["ACCEPTED"] ?: 0,
        failed = grouped["FAILED"] ?: 0,
        unknown = (grouped["UNKNOWN"] ?: 0) + normalized.count { it !in known } +
            (requested - statuses.size).coerceAtLeast(0),
        skipped = grouped["SKIPPED"] ?: 0,
        limited = grouped["LIMITED"] ?: 0
    )
}

fun resolveBatchCounts(counters: List<Int?>, states: List<String>, requested: Int): BatchCounts {
    if (requested >= 0 && counters.size == 5 && counters.all { it != null && it >= 0 } &&
        counters.sumOf { it!!.toLong() } == requested.toLong())
        return BatchCounts(counters[0]!!, counters[1]!!, counters[2]!!, counters[3]!!, counters[4]!!)
    return batchCountsFromRows(states, requested)
}
