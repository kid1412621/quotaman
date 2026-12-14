package me.nanova.quotaman.data

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsageParsingTest {
    private val now = Instant.parse("2026-12-11T00:00:00Z")

    @Test fun readsClaudeSessionAndWeeklyWindows() {
        val body = JSONObject()
            .put("five_hour", JSONObject().put("utilization", 26).put("resets_at", "2026-12-11T05:00:00Z"))
            .put("seven_day", JSONObject().put("utilization", 4).put("resets_at", "2026-12-17T00:00:00Z"))
            .put("limits", JSONArray().put(JSONObject()
                .put("kind", "weekly_scoped")
                .put("percent", 12)
                .put("resets_at", "2026-12-17T00:00:00Z")
                .put("scope", JSONObject().put("model", JSONObject().put("display_name", "Opus")))))
        val reading = readClaudeUsage(body, now, "Max")
        assertEquals("Max", reading.subscriptionPlan)
        assertEquals(18000L, reading.allowances.first { it.id == "session" }.windowSeconds)
        assertEquals(74.0, reading.allowances.first { it.id == "session" }.remainingPercent!!, 0.0)
        assertEquals("Weekly · Opus", reading.allowances.first { it.id == "model/opus" }.label)
    }

    @Test fun prefersTheChatOrganization() {
        val body = """[{"uuid":"11111111-1111-1111-1111-111111111111","capabilities":["api"]},{"uuid":"22222222-2222-2222-2222-222222222222","capabilities":["chat","claude_max"]}]"""
        val (id, plan) = claudeChatOrganization(body)!!
        assertEquals("22222222-2222-2222-2222-222222222222", id)
        assertEquals("Max", plan)
    }

    @Test fun readsGeminiPoolsAsRemainingPercent() {
        val body = """)]}'
[{"data":{"viewer":{"if_can_see_usage_limits":{"rpcs":{"getUsageInfo":{"subscriptionTier":"TIER1","pools":[
{"poolType":"GXU_FIVE_HOURLY","percentageUsed":0.26,"gxu":{"windowRefreshesAt":"2026-12-11T05:00:00Z"}},
{"poolType":"GXU_WEEKLY","percentageUsed":0.04,"gxu":{"windowRefreshesAt":"2026-12-17T00:00:00Z"}}
]}}}}}}]"""
        val reading = (readGeminiUsage(body, now) as GeminiRead.Ready).reading
        assertEquals("Pro", reading.subscriptionPlan)
        assertEquals(18000L, reading.allowances.first { it.id == "five-hour" }.windowSeconds)
        assertEquals(74.0, reading.allowances.first { it.id == "five-hour" }.remainingPercent!!, 0.0)
        assertEquals(96.0, reading.allowances.first { it.id == "weekly" }.remainingPercent!!, 0.0)
    }

    @Test fun readsAntigravityGroupsAndTreatsAMissingFractionAsExhausted() {
        val body = JSONObject().put("groups", JSONArray().put(JSONObject()
            .put("displayName", "Gemini Models")
            .put("buckets", JSONArray()
                .put(JSONObject().put("bucketId", "gemini-weekly").put("displayName", "Weekly").put("remainingFraction", 0.76).put("resetTime", "2026-12-17T00:00:00Z"))
                .put(JSONObject().put("bucketId", "gemini-5h").put("displayName", "Five-Hour").put("resetTime", "2026-12-11T05:00:00Z")))))
        val reading = readAntigravityQuota(body, now, "Pro")
        assertEquals(76.0, reading.allowances.first { it.id == "gemini-weekly" }.remainingPercent!!, 0.0)
        assertEquals(0.0, reading.allowances.first { it.id == "gemini-5h" }.remainingPercent!!, 0.0)
        assertEquals("Gemini · weekly", reading.allowances.first().label)
    }

    @Test fun labelsGoogleAiPlansInsteadOfTheAntigravityProductName() {
        val plus = JSONObject()
            .put("paidTier", JSONObject().put("id", "g1-plus-tier").put("name", "Antigravity Starter plan"))
            .put("currentTier", JSONObject().put("id", "free-tier").put("name", "Antigravity Starter plan"))
        assertEquals("AI Plus", antigravityPlan(plus))
        val pro = JSONObject().put("paidTier", JSONObject().put("id", "g1-pro-tier").put("name", "Google AI Pro"))
        assertEquals("AI Pro", antigravityPlan(pro))
        val lite = JSONObject().put("paidTier", JSONObject().put("id", "g1-ultra-lite-tier").put("name", "Google AI Ultra"))
        assertEquals("AI Ultra 5x", antigravityPlan(lite))
        val full = JSONObject().put("paidTier", JSONObject().put("id", "g1-ultra-tier").put("name", "Google AI Ultra"))
        assertEquals("AI Ultra 20x", antigravityPlan(full))
        val starter = JSONObject().put("paidTier", JSONObject().put("id", "free-tier").put("name", "Antigravity Starter plan"))
        assertEquals("Starter", antigravityPlan(starter))
    }

    @Test fun readsAnAuthorizationCodeFromTheCallbackOrABarePaste() {
        assertEquals("abc", authorizationCode("https://antigravity.google/oauth-callback?code=abc&state=xyz", "xyz"))
        assertNull(authorizationCode("https://antigravity.google/oauth-callback?code=abc&state=other", "xyz"))
        assertEquals("4/abc", authorizationCode("4/abc", "xyz"))
        assertEquals("abc", authorizationCode("http://localhost:43123/auth/callback?code=abc&state=xyz", "xyz"))
        assertNull(authorizationCode("http://localhost:43123/auth/callback?code=abc", "xyz"))
        assertNull(authorizationCode("not a code", "xyz"))
    }

    @Test fun readsTheLoopbackCallbackAndIgnoresOtherLocalRequests() {
        val redirect = "http://localhost:43123/auth/callback"
        assertEquals(
            "http://localhost:43123/auth/callback?code=abc&state=xyz",
            loopbackCallbackUrl(redirect, "GET /auth/callback?code=abc&state=xyz HTTP/1.1\r\nHost: localhost\r\n\r\n"),
        )
        assertNull(loopbackCallbackUrl(redirect, "GET /favicon.ico HTTP/1.1\r\n\r\n"))
        assertNull(loopbackCallbackUrl(redirect, "GET /auth/callback HTTP/1.1\r\nHost: localhost\r\n\r\n"))
        assertNull(loopbackCallbackUrl(redirect, "GET /auth/callback?code=abc HTTP/1.1\r\nHost: localhost\r\n\r\n"))
        val claude = "http://localhost:43123/callback"
        assertEquals(
            "http://localhost:43123/callback?code=abc&state=xyz",
            loopbackCallbackUrl(claude, "GET /callback?code=abc&state=xyz HTTP/1.1\r\nHost: localhost\r\n\r\n"),
        )
    }

    @Test fun splitsAPastedClaudeCodeFromItsState() {
        assertEquals("abc", claudeAuthorizationCode("abc#xyz", "xyz"))
        assertNull(claudeAuthorizationCode("abc#other", "xyz"))
        assertEquals("abc", claudeAuthorizationCode("http://localhost:9/callback?code=abc&state=xyz", "xyz"))
    }

    @Test fun replacesTheWholeChatGptSessionCookieFamily() {
        val merged = mergeSessionCookies(
            "__Secure-next-auth.session-token.0=old; __Secure-next-auth.session-token.1=tail; cf_clearance=keep",
            listOf("__Secure-next-auth.session-token.0=new; Path=/; Secure"),
        ) { it.startsWith("__Secure-next-auth.session-token") || it == "cf_clearance" }
        assertEquals("cf_clearance=keep; __Secure-next-auth.session-token.0=new", merged)
    }
}
