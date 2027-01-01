package com.fish.mags

// No Android, JSON implementation or test framework required. Runs the production rules.
fun main() {
    var count = 0
    fun test(name: String, body: () -> Unit) {
        try { body(); count++; println("PASS $name") }
        catch (e: Throwable) { throw AssertionError("FAIL $name", e) }
    }
    fun SearchRequests.first(q: String = "synthetic", s: String = "seed"): SearchTicket =
        requireNotNull(begin(q, s))

    for (callback in listOf("success", "error", "cancel", "finally", "history")) {
        test("old $callback cannot write") {
            val gate = SearchRequests()
            val old = gate.first("old")
            val current = gate.first("new")
            var state = "new-state"
            if (gate.isCurrent(old)) state = "stale-$callback"
            check(state == "new-state")
            check(!gate.accept(old, 1, "old-version"))
            check(!gate.fail(old) && !gate.acceptHistory(old))
            check(!gate.finish(old))
            check(gate.isCurrent(current))
        }
    }
    test("same query restarts generation") {
        val gate = SearchRequests(); val a = gate.first(); val b = gate.first()
        check(b.generation > a.generation && b.id > a.id)
        check(b.version == null && !gate.isCurrent(a))
    }
    test("sort change starts at first page without old version") {
        val gate = SearchRequests(); val a = gate.first()
        check(gate.accept(a, 1, "v1"))
        val b = gate.first(s = "date")
        check(b.version == null && b.page == 1 && !gate.isCurrent(a))
    }
    test("refresh clears version") {
        val gate = SearchRequests(); val a = gate.first(); check(gate.accept(a, 1, "v1"))
        val b = gate.first(); check(b.version == null)
        check(gate.accept(b, 1, "v2"))
    }
    test("old continuation cannot replace new search") {
        val gate = SearchRequests(); val a = gate.first(); check(gate.accept(a, 1, "v1"))
        val old = requireNotNull(gate.begin("synthetic", "seed", 2, restart = false))
        check(old.version == "v1")
        gate.first()
        check(!gate.accept(old, 2, "v1") && !gate.finish(old))
    }
    test("wrong version and page rejected without rebinding") {
        val gate = SearchRequests(); val a = gate.first(); check(gate.accept(a, 1, "v1"))
        val b = requireNotNull(gate.begin("synthetic", "seed", 2, restart = false))
        check(!gate.accept(b, 2, "v2")); check(!gate.accept(b, 3, "v1"))
        check(gate.context().version == "v1"); check(gate.accept(b, 2, "v1"))
    }
    test("duplicate success and finally consumed once") {
        val gate = SearchRequests(); val a = gate.first(); var writes = 0
        repeat(2) { if (gate.accept(a, 1, "v1")) writes++ }
        check(writes == 1); check(gate.finish(a)); check(!gate.finish(a))
    }
    test("duplicate error and history callbacks consumed once") {
        val gate = SearchRequests(); val a = gate.first()
        check(gate.fail(a)); check(!gate.fail(a) && !gate.accept(a, 1, "v1"))
        check(!gate.acceptHistory(a))
        val b = gate.first(); check(gate.accept(b, 1, "v2"))
        check(!gate.fail(b)); check(gate.acceptHistory(b)); check(!gate.acceptHistory(b))
    }
    test("continuation back to page one preserves version") {
        val gate = SearchRequests(); val a = gate.first(); check(gate.accept(a, 1, "v1"))
        val b = requireNotNull(gate.begin("synthetic", "seed", 1, restart = false))
        check(b.version == "v1"); check(gate.accept(b, 1, "v1"))
    }
    test("missing version and unbound continuation rejected") {
        val gate = SearchRequests(); val a = gate.first()
        check(!gate.accept(a, 1, null)); check(!gate.accept(a, 1, ""))
        check(gate.begin("synthetic", "seed", 2, restart = false) == null)
    }
    test("continuation query sort must match") {
        val gate = SearchRequests(); val a = gate.first(); check(gate.accept(a, 1, "v1"))
        check(gate.begin("different", "seed", 2, false) == null)
        check(gate.begin("synthetic", "date", 2, false) == null)
    }
    test("source test context invalidated by same word refresh and paging") {
        val gate = SearchRequests(); val a = gate.first(); check(gate.accept(a, 1, "v1"))
        val ctx = gate.context(); check(gate.matches(ctx))
        gate.begin("synthetic", "seed", 2, false); check(!gate.matches(ctx))
        val ctx2 = gate.context(); gate.first(); check(!gate.matches(ctx2))
    }
    test("leaving page invalidates search and source context") {
        val gate = SearchRequests(); val a = gate.first(); val ctx = gate.context()
        gate.invalidate(); check(!gate.isCurrent(a) && !gate.matches(ctx) && !gate.hasVersion())
    }
    fun evidence(expected: Long? = 100, complete: Boolean = true, status: String = "META_MATCH",
                 percent: Double? = 100.0, taskSucceeded: Boolean = true,
                 actualFiles: Long? = 3, expectedFiles: Long? = 3, actual: Long? = 100) =
        VerificationEvidence(true, actual, expected, percent, status, complete, taskSucceeded,
            actualFiles, expectedFiles)
    test("unknown expected never 100 or checkmark") {
        for (n in listOf(null, 0L, -1L)) {
            val d = verificationDisplay(evidence(expected = n)); check(d.percent == null && !d.matched)
        }
    }
    test("incomplete scan never 100 or checkmark") {
        val d = verificationDisplay(evidence(complete = false)); check(d.percent == null && !d.matched)
    }
    test("unknown task never 100 or checkmark") {
        val d = verificationDisplay(evidence(taskSucceeded = false)); check(d.percent == null && !d.matched)
    }
    test("queued accepted failed unknown tasks are not completed") {
        for (s in listOf(null, "QUEUED", "ACCEPTED", "FAILED", "UNKNOWN", "future-state")) {
            check(!taskIsComplete(s))
            val d = verificationDisplay(evidence(taskSucceeded = taskIsComplete(s)))
            check(d.percent == null && !d.matched)
        }
        check(taskIsComplete("COMPLETED"))
    }
    test("traversal requires complete state flag and no lower bound") {
        check(traversalIsComplete("COMPLETE", true, false))
        for (s in listOf(null, "UNKNOWN", "TRUNCATED", "PARTIAL")) check(!traversalIsComplete(s, true, false))
        check(!traversalIsComplete("COMPLETE", false, false))
        check(!traversalIsComplete("COMPLETE", true, true))
        check(!traversalIsComplete("COMPLETE", true, null))
        check(!traversalIsComplete("COMPLETE", null, false))
    }
    test("complete matched verification") {
        val d = verificationDisplay(evidence()); check(d.percent == 100 && d.matched)
    }
    test("null percent preserved and unknown status cannot round to 100") {
        val unknown = verificationDisplay(evidence(percent = null))
        check(unknown.percent == null && !unknown.matched)
        val d = verificationDisplay(evidence(status = "UNKNOWN", percent = 100.0))
        check(d.percent == 99 && !d.matched)
    }
    test("metadata bytes and files must both match exactly") {
        for (e in listOf(evidence(actual = 99), evidence(actualFiles = 2), evidence(actualFiles = 4))) {
            val d = verificationDisplay(e); check(d.percent != 100 && !d.matched)
        }
    }
    test("missing or zero expected files never match") {
        for (n in listOf(null, 0L, -1L)) {
            val d = verificationDisplay(evidence(expectedFiles = n)); check(d.percent == null && !d.matched)
        }
    }
    test("numeric null parsing never invents zero") {
        for (value in listOf(null, Any(), "null", "")) {
            check(nullableLongValue(value) == null && nullableDoubleValue(value) == null)
        }
        check(nullableLongValue(0) == 0L && nullableDoubleValue(0.0) == 0.0)
        check(nullableDoubleValue(Double.NaN) == null && nullableDoubleValue(Double.POSITIVE_INFINITY) == null)
    }
    test("unrecognized and partial status never match") {
        for (s in listOf("PARTIAL", "TRUNCATED", "UNKNOWN", "future-status")) {
            val d = verificationDisplay(evidence(status = s)); check(d.percent != 100 && !d.matched)
        }
    }
    test("batch all failed") {
        val b = batchCountsFromRows(List(3) { "FAILED" }, 3)
        check(b == BatchCounts(failed = 3))
    }
    test("batch all unknown") {
        val b = batchCountsFromRows(List(3) { "UNKNOWN" }, 3)
        check(b == BatchCounts(unknown = 3))
    }
    test("batch mixed accounting") {
        val b = batchCountsFromRows(listOf("accepted", "accepted", "failed", "unknown") +
            List(3) { "skipped" } + List(4) { "limited" }, 11)
        check(b.accepted + b.failed + b.unknown + b.skipped + b.limited == 11)
        check(b.accepted == 2 && b.unknown == 1 && b.limited == 4)
    }
    test("missing batch rows and unknown statuses stay unknown") {
        check(batchCountsFromRows(emptyList(), 3) == BatchCounts(unknown = 3))
        check(batchCountsFromRows(listOf("unexpected", "accepted"), 4) == BatchCounts(1, 0, 3))
    }
    test("explicit batch counters take priority over rows") {
        val b = resolveBatchCounts(listOf(2, 1, 3, 4, 5), List(15) { "ACCEPTED" }, 15)
        check(b == BatchCounts(2, 1, 3, 4, 5))
    }
    test("incomplete or malformed batch counters fall back conservatively") {
        check(resolveBatchCounts(listOf(3, null, null, null, null), emptyList(), 3) == BatchCounts(unknown = 3))
        check(resolveBatchCounts(listOf(3, -1, 0, 0, 0), listOf("FAILED"), 3) == BatchCounts(failed = 1, unknown = 2))
    }
    test("write routes never cross-endpoint retry") {
        for (route in listOf("add", "addall", "fav", "sub", "delhist", "new-write"))
            check(!mayRetryAcrossEndpoints("/api/$route?h=synthetic"))
        check(mayRetryAcrossEndpoints("/api/search?q=synthetic"))
        check(mayRetryAcrossEndpoints("/api/verify?h=synthetic"))
    }
    fun wire(page: Int = 1, total: Int = 21, version: String = "wire-v1") = SearchPageEvidence(
        true, "synthetic", "seed", page, total, ((total + 19) / 20).coerceAtLeast(1), version,
        (0 until (total - (page - 1) * 20).coerceIn(0, 20)).map { "id-${(page - 1) * 20 + it}" }
    )
    test("wire snapshot validates pages and allows exact page revisit") {
        val gate = SearchRequests(); check(gate.acceptResponse(gate.first(), wire()))
        check(gate.acceptResponse(requireNotNull(gate.begin("synthetic", "seed", 2, false)), wire(2)))
        check(gate.acceptResponse(requireNotNull(gate.begin("synthetic", "seed", 1, false)), wire()))
    }
    test("wire wrong query sort status version page rejected") {
        for (bad in listOf(wire().copy(query = "other"), wire().copy(sort = "date"),
            wire().copy(ok = false), wire().copy(version = null), wire().copy(page = 2))) {
            val gate = SearchRequests(); check(!gate.acceptResponse(gate.first(), bad))
        }
    }
    test("wire malformed totals page counts lengths and identities rejected") {
        for (bad in listOf(wire().copy(total = null), wire().copy(total = -1),
            wire().copy(pages = null), wire().copy(pages = 0), wire().copy(pages = 3),
            wire().copy(ids = null), wire().copy(ids = emptyList()),
            wire().copy(ids = List(20) { "repeated" }), wire().copy(ids = List(20) { "" }))) {
            val gate = SearchRequests(); check(!gate.acceptResponse(gate.first(), bad))
        }
    }
    test("wire continuation drift overlap and wrong version rejected") {
        for (bad in listOf(wire(2).copy(total = 22, ids = listOf("new-a", "new-b")),
            wire(2).copy(ids = listOf("id-0")), wire(2).copy(version = "wire-v2"))) {
            val gate = SearchRequests(); check(gate.acceptResponse(gate.first(), wire()))
            val next = requireNotNull(gate.begin("synthetic", "seed", 2, false))
            check(!gate.acceptResponse(next, bad)); check(gate.expire(next))
            check(!gate.hasVersion() && gate.begin("synthetic", "seed", 2, false) == null)
        }
    }
    test("wire empty first page is valid but changed same page is not") {
        val empty = SearchRequests(); check(empty.acceptResponse(empty.first(), wire(total = 0)))
        val gate = SearchRequests(); check(gate.acceptResponse(gate.first(), wire()))
        val again = requireNotNull(gate.begin("synthetic", "seed", 1, false))
        check(!gate.acceptResponse(again, wire().copy(ids = wire().ids!!.reversed())))
    }
    test("snapshot expiry cannot invalidate newer search") {
        val gate = SearchRequests(); val old = gate.first(); val current = gate.first()
        check(!gate.expire(old)); check(gate.isCurrent(current))
        check(gate.expire(current)); check(!gate.hasVersion() && !gate.finish(current))
        check(gate.acceptResponse(gate.first(), wire()))
    }
    test("batch counters must conserve selection without overflow") {
        check(resolveBatchCounts(listOf(3, 0, 0, 0, 0), emptyList(), 2) == BatchCounts(unknown = 2))
        check(resolveBatchCounts(List(5) { Int.MAX_VALUE }, listOf("FAILED"), 1) == BatchCounts(failed = 1))
        check(resolveBatchCounts(listOf(0, 0, 0, 0, 0), emptyList(), 2) == BatchCounts(unknown = 2))
        check(batchCountsFromRows(List(3) { "ACCEPTED" }, 2) == BatchCounts(unknown = 2))
    }
    println("Behavioral contract tests passed: $count")
}
