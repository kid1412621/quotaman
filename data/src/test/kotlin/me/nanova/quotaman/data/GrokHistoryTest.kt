package me.nanova.quotaman.data

import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import kotlinx.coroutines.runBlocking
import me.nanova.quotaman.domain.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GrokHistoryTest {
    private val now = Instant.parse("2026-06-03T03:00:00Z")
    private val day = LocalDate.parse("2026-06-03")
    private val zone = ZoneOffset.ofHours(8)
    private val clock = Clock.fixed(now, zone)
    private val weekly = """{
        "period":{"type":"USAGE_PERIOD_TYPE_WEEKLY","start":"2026-05-25T00:00:00+08:00","end":"2026-06-01T00:00:00+08:00"},
        "onDemandUsed":{"val":"-120"}
    }"""

    private fun reading(history: String, usage: Double = 40.0, at: Instant = now) =
        requireNotNull(readGrokUsage(JSONObject("""{"config":{
            "creditUsagePercent":$usage,
            "currentPeriod":{"type":"USAGE_PERIOD_TYPE_WEEKLY","end":"2026-06-08T00:00:00Z"},
            "history":[$history]
        }}"""), at))

    @Test fun weeklyAndMonthlyPeriodsSurviveStorageWithoutInventingDailyValues() {
        val result = reading("""$weekly,
            {"billingCycle":{"year":2026,"month":4},"includedUsed":{"val":1800},
             "onDemandUsed":{},"totalUsed":{"val":"1800"}}""")
        val saved = decodeReading(JSONObject(encodeReading(result).toString()))
        assertEquals(result, saved)
        assertEquals(listOf(
            BillingPeriodUsage(LocalDate.parse("2026-05-25"), LocalDate.parse("2026-06-01"), onDemandCents = 120),
            BillingPeriodUsage(LocalDate.parse("2026-04-01"), LocalDate.parse("2026-05-01"), 1800, 0, 1800),
        ), saved.billingHistory)
        val baseline = Account(AccountStatus.CONNECTED).refreshed(saved, zone)
        assertTrue(baseline.burn.isEmpty())
        val updated = baseline.refreshed(reading("", 47.5, now.plusSeconds(600)), zone)
        assertEquals(result.billingHistory, updated.reading!!.billingHistory)
        val state = MonitorState(false, emptyMap(), mapOf(Provider.GROK to updated), emptySet(), emptyMap())
        val days = state.providerBurn(Provider.GROK, day.minusDays(30), day).single()
        assertEquals("%", days.unit)
        assertTrue(days.values.dropLast(1).all { it == null })
        assertEquals(7.5, days.values.last()!!, 1e-6)
        assertEquals(1.0, state.combinedBurn(listOf(Provider.GROK), day, day).single().values.single()!!, 0.0)
    }

    @Test fun correctionsReplaceThePeriodAndIgnoreBadOrExpiredRows() {
        val baseline = Account(AccountStatus.CONNECTED).refreshed(reading(weekly), zone)
        val next = reading("""${weekly.replace("-120", "80")},
            {"period":{"start":"bad","end":"2026-06-01T00:00:00Z"},"totalUsed":{}},
            {"billingCycle":{"year":2026,"month":15},"totalUsed":{}},
            {"billingCycle":{"year":2026,"month":4},"totalUsed":{"val":"bad"}},
            {"billingCycle":{"year":2025,"month":4},"totalUsed":{}},
            {"billingCycle":{"year":2027,"month":4},"totalUsed":{}}
        """, at = now.plusSeconds(60))
        val period = baseline.refreshed(next, zone).reading!!.billingHistory.single()
        assertEquals(80L, period.onDemandCents)
        assertNull(period.totalCents)
        val legacy = encodeReading(next).apply { remove("billing_history") }
        assertTrue(decodeReading(legacy).billingHistory.isEmpty())
    }

    @Test fun reauthenticationRequiresBothGrokUserAndAccountToMatch() {
        fun credential(user: String, id: String, suffix: String): StoredCredential {
            val claims = JSONObject().put("sub", user).toString().toByteArray()
            val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims)
            return StoredCredential("header.$payload.$suffix", accountId = id)
        }
        val old = credential("one", "team", "old")
        assertTrue(old.matchesBurnAccount(Provider.GROK, credential("one", "team", "new")))
        assertFalse(old.matchesBurnAccount(Provider.GROK, credential("two", "team", "new")))
        assertFalse(old.matchesBurnAccount(Provider.GROK, credential("one", "other", "new")))
        assertFalse(old.matchesBurnAccount(Provider.GROK, StoredCredential("opaque", accountId = "team")))
    }

    @Test fun emptyCreditsHistoryLoadsEarlierCyclesWithoutChangingTheLiveQuota() = runBlocking {
        val adapter = GrokAdapter(clock) { url, headers ->
            assertEquals("user-a", headers["x-userid"])
            when (url.substringAfterLast('/')) {
                "billing?format=credits" -> Response(200, """{"config":{"creditUsagePercent":40,"history":[]}}""")
                "billing" -> Response(200, """{"config":{"monthlyLimit":{"val":1000},"used":{"val":980},
                    "history":[{"period":{},"billingCycle":{"year":2026,"month":5},"includedUsed":{"val":320}}]}}""")
                "settings" -> Response(200, """{"subscription_tier_display":"Pro"}""")
                else -> error("Unexpected Grok request")
            }
        }
        val result = adapter.fetch(StoredCredential("fake", accountId = "user-a")) as FetchResult.Success
        assertEquals(60.0, result.reading.primary!!.remainingPercent!!, 0.0)
        assertEquals("Pro", result.reading.subscriptionPlan)
        assertEquals(320L, result.reading.billingHistory.single().includedCents)
    }

    @Test fun currentWeeklySnapshotsSurviveZeroDollarMonthsAndResetWithoutInflatingDailyBurn() = runBlocking {
        var percent = 37
        val adapter = GrokAdapter(clock) { url, _ ->
            when (url.substringAfterLast('/')) {
                "billing?format=credits" -> Response(200, """{"config":{"creditUsagePercent":$percent,
                    "currentPeriod":{"type":"USAGE_PERIOD_TYPE_WEEKLY","start":"2026-06-01T00:00:00Z",
                    "end":"2026-06-08T00:00:00Z"}}}""")
                "billing" -> Response(200, """{"config":{"history":[{"billingCycle":{"year":2026,"month":5},
                    "includedUsed":{},"onDemandUsed":{},"totalUsed":{}}]}}""")
                else -> Response(404, "")
            }
        }
        suspend fun fetch() = (adapter.fetch(StoredCredential("fake")) as FetchResult.Success).reading
        val baseline = Account(AccountStatus.CONNECTED).refreshed(fetch(), zone)
        assertTrue(baseline.burn.isEmpty())
        percent = 41
        val updated = baseline.refreshed(fetch().copy(fetchedAt = now.plusSeconds(60)), zone)
        val saved = decodeReading(JSONObject(encodeReading(updated.reading!!).toString()))
        assertEquals(2, saved.billingHistory.size)
        assertEquals(day, saved.billingHistory.first().observedOn)
        assertEquals(41.0, saved.billingHistory.first().creditUsagePercent!!, 0.0)
        assertEquals(0L, saved.billingHistory.last().totalCents)
        assertEquals(4.0, updated.burn.getValue(day).getValue("build:%"), 1e-6)
        val prior = weekly.replace("2026-06-01", "2026-06-08").replace("2026-05-25", "2026-06-01")
        val later = updated.refreshed(reading(prior, 1.0, Instant.parse("2026-06-09T00:00:00Z")), zone)
        val merged = later.reading!!.billingHistory.first()
        assertEquals(120L, merged.onDemandCents)
        assertEquals(day, merged.observedOn)
        assertEquals(41.0, merged.creditUsagePercent!!, 0.0)
        val final = prior.replace("\"onDemandUsed\"", "\"creditUsagePercent\":52,\"onDemandUsed\"")
        val corrected = later.refreshed(reading(final, at = Instant.parse("2026-06-10T00:00:00Z")), zone)
        assertEquals(52.0, corrected.reading!!.billingHistory.first().creditUsagePercent!!, 0.0)
        assertNull(corrected.reading!!.billingHistory.first().observedOn)
    }

    @Test fun historyWithoutCurrentCounterPreservesCachedQuotaAge() = runBlocking {
        val adapter = GrokAdapter(clock) { url, _ ->
            when (url.substringAfterLast('/')) {
                "billing?format=credits" -> Response(200, """{"config":{"history":[$weekly]}}""")
                "settings" -> Response(404, "")
                else -> error("A complete history needs no second lookup")
            }
        }
        val history = (adapter.fetch(StoredCredential("fake")) as FetchResult.Success).reading
        assertTrue(history.allowances.isEmpty())
        assertEquals(120L, history.billingHistory.single().onDemandCents)
        val previous = reading("", at = now.minusSeconds(60))
        val saved = Account(AccountStatus.CONNECTED).refreshed(previous, zone).refreshed(history, zone)
        assertEquals(previous.fetchedAt, saved.reading!!.fetchedAt)
        assertEquals(history.billingHistory, saved.reading!!.billingHistory)
        assertTrue(saved.burn.isEmpty())
    }

    @Test fun optionalLookupFailureKeepsQuotaAndAuthFailuresNeverRetryBilling() = runBlocking {
        val adapter = GrokAdapter(clock) { url, _ ->
            if (url.endsWith("format=credits")) Response(200, """{"config":{"creditUsagePercent":25}}""")
            else throw IOException()
        }
        val result = adapter.fetch(StoredCredential("fake")) as FetchResult.Success
        assertEquals(75.0, result.reading.primary!!.remainingPercent!!, 0.0)
        val expired = GrokAdapter(clock) { url, _ ->
            assertTrue(url.endsWith("format=credits"))
            Response(401, "")
        }
        assertEquals(FetchResult.Failed(AccountStatus.SIGN_IN_EXPIRED), expired.fetch(StoredCredential("fake")))
    }

    private val header = "Billing Item ID,Event Time,Product,Charge Category,Principal Type,Principal ID,Usage"
    private val item = """a,2026-06-01T17:00:00Z,grok-build,usage,user,user-a,"{""Prompt text tokens"":""12"",""completion-text-tokens"":""4""}" """
        .trimEnd()

    @Test fun importFiltersAccountAndProductAndReplacesDailyTotalsWithoutLosingLocalBurn() {
        val csv = listOf(
            "\uFEFF$header", item, item, item.replaceFirst("a,", "b,"),
            item.replace("user-a", "user-b").replaceFirst("a,", "c,"),
            item.replace("grok-build", "grok-bot").replaceFirst("a,", "d,"),
            item.replace("2026-06-01", "2025-06-01").replaceFirst("a,", "e,"),
            item.replace("2026-06-01", "2026-07-01").replaceFirst("a,", "f,"),
        ).joinToString("\r\n")
        val parsed = readGrokTokens(csv.reader(), setOf("user-a"), day, zone)
        assertNull(parsed.unmatchedIdHint)
        val days = parsed.days
        val yesterday = day.minusDays(1)
        assertEquals(mapOf(yesterday to 32L), days)
        val account = Account(AccountStatus.CONNECTED, reading(""), burn = mapOf(yesterday to mapOf("build:%" to 5.0)))
        val imported = account.withGrokTokens(days, day).withGrokTokens(days, day)
            .refreshed(reading("", at = now.plusSeconds(60)), zone)
        val state = MonitorState(false, emptyMap(), mapOf(Provider.GROK to imported), emptySet(), emptyMap())
        val series = state.providerBurn(Provider.GROK, yesterday, day)
        assertEquals(listOf(32.0, null), series.first().values)
        assertEquals(setOf(yesterday), series.first().reportedDates)
        assertEquals(5.0, series.last().values.first()!!, 0.0)
        val overall = state.combinedBurn(listOf(Provider.GROK), yesterday, day)
        assertEquals(32.0, overall.first().values.first()!!, 0.0)
        assertEquals(1.0, overall.last().values.first()!!, 0.0)
    }

    @Test fun personalDashboardCountsCursorItemsAndSkipsOtherProducts() {
        val csv = """
            Billing Item ID,Event Time,Product,Charge Category,Usage Type,Principal Type,Principal ID,Usage,Pricing Currency,Pricing Contracted,Model,User Email
            a,2026-06-01T17:30:20.123Z,cursor,usage,included,user,user-a,"{""prompt-text-tokens"":""12"",""completion-text-tokens"":""7"",""cache-write-text-tokens"":""4"",""cached-prompt-text-tokens"":""30""}",USD,0,,a@example.org
            b,2026-06-02T17:30:20.123Z,cursor,usage,included,user,user-a,"{""completion-text-tokens"":""5""}",USD,0,,a@example.org
            c,2026-06-02T17:30:20.123Z,grok-chat,usage,included,user,user-a,"{""Completion text tokens"":""6""}",USD,0,,a@example.org
            d,2026-06-02T17:30:20.123Z,grok-voice,usage,free,user,user-a,"{""Audio seconds"":""12""}",USD,0,,a@example.org
        """.trimIndent()
        assertEquals(mapOf(day.minusDays(1) to 53L, day to 5L), readGrokTokens(csv.reader(), setOf("user-a"), day, zone).days)
    }

    @Test fun cursorAndBuildUseOneBillingItemIdAndRequireTheSameAccount() {
        val cursor = item.replace("grok-build", "cursor")
        val csv = listOf(header, cursor, item, item.replaceFirst("a,", "b,"),
            cursor.replace("user-a", "other").replaceFirst("a,", "c,")).joinToString("\n")
        assertEquals(mapOf(day.minusDays(1) to 32L), readGrokTokens(csv.reader(), setOf("user-a"), day, zone).days)
        assertThrows(GrokAccountMismatch::class.java) { readGrokTokens(csv.reader(), setOf("different"), day, zone) }
    }

    @Test fun invalidExportFailsBeforeSavingAnyDays() {
        for (bad in listOf(item.dropLast(1), item.replace("12", "-1"), "truncated")) {
            val csv = "$header\n$item\n${bad.replaceFirst("a,", "b,")}"
            assertTrue(runCatching { readGrokTokens(csv.reader(), setOf("user-a"), day, zone) }.isFailure)
        }
    }

    private fun importIds(type: String?, principal: String, camelCase: Boolean = false): Set<String> {
        val claims = JSONObject().put("sub", "subject")
            .put(if (camelCase) "principalType" else "principal_type", type)
            .put(if (camelCase) "principalId" else "principal_id", principal)
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toString().toByteArray())
        return StoredCredential("header.$payload.signature", accountId = "signin").grokImportIds()
    }

    @Test fun personalBillingIdCanDifferFromLoginAndTeamMembershipDoesNotAuthorizePersonalUsage() = runBlocking {
        val billing = "3894C73B-1F57-4A2B-A983-6A194671E5ED"
        val ids = importIds("User", billing)
        assertEquals(setOf("subject", "signin", billing.lowercase()), ids)
        val row = item.replace("user-a", " ${billing.lowercase()} ").replace("grok-build", "cursor")
        val parsed = readGrokTokens("$header\n$row".reader(), ids, day, zone)
        val result = parsed.importOrReview("…gnin", null) { days, link ->
            assertNull(link)
            GrokImportResult.Imported(days.size, days.keys.max())
        }
        assertEquals(GrokImportResult.Imported(1, day.minusDays(1)), result)
        assertTrue(importIds("Team", billing).isEmpty())
        assertTrue(importIds("Organization", billing).isEmpty())
        assertFalse(billing.lowercase() in importIds(null, billing))
    }

    @Test fun camelCasePersonalPrincipalMatchesCursorWithoutReviewAndTeamIsExcluded() = runBlocking {
        val ids = importIds("User", "billing-1234", camelCase = true)
        assertEquals(importIds("User", "billing-1234"), ids)
        val csv = "$header\n$item".replace("user-a", "billing-1234").replace("grok-build", "cursor")
        val parsed = readGrokTokens(csv.reader(), ids, day, zone)
        val imported = parsed.importOrReview("…gnin", null) { days, link ->
            assertNull(link)
            GrokImportResult.Imported(days.size, days.keys.max())
        }
        assertEquals(GrokImportResult.Imported(1, day.minusDays(1)), imported)
        assertTrue(importIds("Team", "team-id", camelCase = true).isEmpty())
        assertTrue(importIds("Organization", "org-id", camelCase = true).isEmpty())
    }

    @Test fun oneUnmatchedPersonalExportNeedsExplicitReviewAndWritesOnlyItsDatedTotals() = runBlocking {
        val rows = (1..1081).map { index ->
            val date = LocalDate.of(2026, 5, 28).plusDays((index % 4).toLong())
            item.replaceFirst("a,", "$index,").replace("2026-06-01", date.toString())
                .replace("grok-build", "cursor").replace("user-a", "billing-1234")
        }
        val csv = (listOf(header) + rows + rows.last()).joinToString("\n")
        var saved: Map<LocalDate, Long>? = null
        val parsed = readGrokTokens(csv.reader(), setOf("login-5678"), day, zone)
        val review = parsed.importOrReview("…5678", null) { days, link ->
            assertNull(link)
            saved = days
            GrokImportResult.Imported(days.size, days.keys.max())
        } as GrokImportResult.Review
        assertNull(saved)
        assertEquals("…1234", review.fileId)
        assertEquals("…5678", review.connectedId)
        assertEquals(4, review.days)
        assertEquals(LocalDate.parse("2026-05-29"), review.first)
        assertEquals(LocalDate.parse("2026-06-01"), review.latest)
        assertEquals(GrokImportResult.Imported(4, review.latest), review.confirm(false))
        assertEquals(1081L * 16L, saved!!.values.sum())
    }

    @Test fun rememberedLinkIsScopedToTheExactTwoIdentitiesAndCanBeForgotten() = runBlocking {
        val ids = setOf("subject-1111", "login-2222")
        var remembered: String? = null
        var writes = 0
        suspend fun select(row: String = item, account: Set<String> = ids): GrokImportResult {
            val parsed = readGrokTokens("$header\n$row".reader(), account, day, zone)
            return parsed.importOrReview("…2222", remembered) { days, link ->
                writes++
                if (link != null) remembered = link
                GrokImportResult.Imported(days.size, days.keys.max())
            }
        }
        val review = select() as GrokImportResult.Review
        assertEquals(0, writes)
        review.confirm(true)
        assertNotNull(remembered)
        assertFalse(remembered!!.contains("user-a"))
        val newFile = item.replace("grok-build", "cursor").replace("2026-06-01", "2026-06-02")
        assertTrue(select(newFile, ids.reversed().toSet()) is GrokImportResult.Imported)
        assertEquals(2, writes)
        // Identical masked suffixes do not establish a match.
        assertTrue(select(item.replace("user-a", "another-user-a")) is GrokImportResult.Review)
        assertTrue(select(account = setOf("other-1111", "login-2222")) is GrokImportResult.Review)
        assertEquals(2, writes)
        remembered = null
        assertTrue(select() is GrokImportResult.Review)
        assertEquals(2, writes)
    }

    @Test fun rememberedLinkCannotCombineUsersOrOverrideAnExactMatch() = runBlocking {
        val account = setOf("login")
        val parsed = readGrokTokens("$header\n$item".reader(), account, day, zone)
        var remembered: String? = null
        val review = parsed.importOrReview("…ogin", null) { days, link ->
            remembered = link
            GrokImportResult.Imported(days.size, days.keys.max())
        } as GrokImportResult.Review
        review.confirm(true)
        val other = item.replace("user-a", "unknown").replaceFirst("a,", "b,")
        assertThrows(GrokAccountMismatch::class.java) {
            readGrokTokens("$header\n$item\n$other".reader(), account, day, zone)
        }
        val exact = other.replace("unknown", "login").replace("12", "20")
        val mixed = readGrokTokens("$header\n$item\n$exact".reader(), account, day, zone)
        val result = mixed.importOrReview("…ogin", remembered) { days, link ->
            assertNull(link)
            assertEquals(24L, days.values.single())
            GrokImportResult.Imported(days.size, days.keys.max())
        }
        assertTrue(result is GrokImportResult.Imported)
    }

    @Test fun mixedFilesUseOnlyAnExactMatchRegardlessOfRowOrder() {
        val other = item.replace("user-a", "user-b").replace("12", "73")
        val csv = listOf(header, other, item).joinToString("\n")
        val parsed = readGrokTokens(csv.reader(), setOf("user-a"), day, zone)
        assertNull(parsed.unmatchedIdHint)
        assertEquals(16L, parsed.days.values.single())
        assertThrows(GrokAccountMismatch::class.java) {
            readGrokTokens(csv.reader(), setOf("user-a", "user-b"), day, zone)
        }
        assertThrows(GrokAccountMismatch::class.java) {
            readGrokTokens("$header\n${item.replace("user-a", "")}".reader(), setOf("user-a"), day, zone)
        }
    }

    private val connected = StoredCredential("test-token", accountId = "sign-in-id")
    private val csvItem = item.replace("grok-build", "cursor")
    private val csvWithEmail = "$header,User Email\n$csvItem, Alice+dev@Example.org "
    private val profile = """{"sub":"sign-in-id","email":"alice+dev@example.org","email_verified":true}"""

    private suspend fun importWithProfile(
        csv: String = csvWithEmail,
        response: () -> Response,
    ): GrokImportResult {
        val adapter = GrokAdapter(clock) { url, headers ->
            assertEquals("https://auth.x.ai/oauth2/userinfo", url)
            assertEquals(mapOf("Authorization" to "Bearer test-token"), headers)
            response()
        }
        val parsed = readGrokTokens(csv.reader(), connected.grokImportIds(), day, zone)
        return parsed.importOrReview("…n-id", null, { adapter.verifiedEmail(connected) }) { days, link ->
            assertNull(link)
            GrokImportResult.Imported(days.size, days.keys.max())
        }
    }

    @Test fun verifiedEmailMatchesPersonalCursorExportDespiteDifferentIds() = runBlocking {
        var calls = 0
        val second = csvItem.replaceFirst("a,", "b,").replace("2026-06-01", "2026-06-02")
        val result = importWithProfile("$csvWithEmail\n$second,alice+dev@example.org") {
            calls++
            Response(200, profile)
        }
        assertEquals(1, calls)
        assertEquals(GrokImportResult.Imported(2, day), result)
    }

    @Test fun unverifiedOrWrongProfileAndOfflineLookupKeepManualReview() = runBlocking {
        for (body in listOf(
            profile.replace("true", "false"),
            profile.replace("true", "\"true\""),
            profile.replace("sign-in-id", "another-id"),
            """{"sub":"sign-in-id","email":"alice+dev@example.org"}""",
            """{"email_verified":true,"email":"alice+dev@example.org"}""",
            "invalid JSON",
        )) {
            val result = importWithProfile { Response(200, body) } as GrokImportResult.Review
            assertEquals(GrokImportResult.EmailCheck.UNVERIFIED, result.emailCheck)
        }
        val offline = importWithProfile { throw IOException() } as GrokImportResult.Review
        assertEquals(GrokImportResult.EmailCheck.UNVERIFIED, offline.emailCheck)
        assertEquals(GrokImportResult.Imported(1, day.minusDays(1)), offline.confirm(false))
        val expired = importWithProfile { Response(401, profile) } as GrokImportResult.Review
        assertEquals(GrokImportResult.EmailCheck.UNVERIFIED, expired.emailCheck)
    }

    @Test fun emailAliasesDoNotOverrideTheReview() = runBlocking {
        for (other in listOf("alice", "alice+other", "a.lice+dev")) {
            val result = importWithProfile { Response(200, profile.replace("alice+dev", other)) }
            assertEquals(GrokImportResult.EmailCheck.DIFFERENT, (result as GrokImportResult.Review).emailCheck)
        }
    }

    @Test fun missingOrInconsistentEmailsDoNotTriggerProfileLookup() = runBlocking {
        val other = csvItem.replaceFirst("a,", "b,")
        for (csv in listOf(
            "$header\n$csvItem",
            "$csvWithEmail\n$other,",
            "$csvWithEmail\n$other,other@example.org",
            "$header,User Email\n$csvItem,a***@example.org",
            "$header,User Email\n$csvItem,invalid",
        )) {
            val review = importWithProfile(csv) { error("Unexpected profile lookup") } as GrokImportResult.Review
            assertEquals(GrokImportResult.EmailCheck.NO_SINGLE_ADDRESS, review.emailCheck)
        }
    }

    @Test fun directIdsAndSavedLinksStillWorkOfflineAndEmailCannotMergePrincipals() = runBlocking<Unit> {
        val direct = csvWithEmail.replace("user-a", "sign-in-id")
        assertTrue(importWithProfile(direct) { error("Direct match") } is GrokImportResult.Imported)
        val parsed = readGrokTokens(csvWithEmail.reader(), connected.grokImportIds(), day, zone)
        var link: String? = null
        val review = parsed.importOrReview("…n-id", null) { days, newLink ->
            link = newLink
            GrokImportResult.Imported(days.size, days.keys.max())
        } as GrokImportResult.Review
        review.confirm(true)
        assertNotNull(link)
        val imported = parsed.importOrReview("…n-id", link, { error("Saved link") }) { days, _ ->
            GrokImportResult.Imported(days.size, days.keys.max())
        }
        assertTrue(imported is GrokImportResult.Imported)
        val other = csvItem.replace("user-a", "user-b").replaceFirst("a,", "b,")
        assertThrows(GrokAccountMismatch::class.java) {
            readGrokTokens("$csvWithEmail\n$other,alice+dev@example.org".reader(), connected.grokImportIds(), day, zone)
        }
    }
}
