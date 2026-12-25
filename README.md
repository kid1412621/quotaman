# Quotaman

Quotaman helps you decide which AI coding tool to use next. It opens in demo mode with six providers. Turn demo mode off in **Settings** or connect a provider to see live data.

- **Quota** shows current limits and reset times. Tap a provider to inspect every window and choose which ones appear on its card. The tightest included limit determines readiness even if you hide that window. Stale readings, expired sign-in, and billing failures count as unknown. A lost connection keeps the last saved values in force until that reading is stale. After three consecutive fetch failures for a provider, **Updates delayed** appears until the next successful refresh. Pull down to retry.
- **Burn** shows usage history for the same providers in the same order. **View burn history** in quota details jumps to that provider’s history. Back returns to its limits.
- **Providers** manages real connections and notifications, including while demo mode is on. Quotaman supports one connection per provider.

## Daily burn

Starting with 0.2.0, Quotaman installs separately from AI Quota Monitor. Connect your providers again and add new widgets. Existing data stays in the previous app.

In **Burn**, tap a section heading to collapse or expand **Overall**, **By provider**, or **By model**. With multiple providers, **By provider** groups their calendars in one panel. Tap an individual row to open its calendar. Closing the group preserves which rows were open. Tap a chip above each provider’s calendar to switch metrics. Tap a day or use the arrows to compare the same date across providers. Each 13-week calendar runs Monday to Sunday in each column. An outline means there is no reading for that metric. A filled neutral square means zero observed change. The strongest color marks the highest range for that window.

For Codex and Grok Build, the calendar shows **Daily tokens** whenever there are token reports in the visible range. Missing days stay blank. **Latest tokens** jumps to the most recent reported day. If no tokens have been reported in that range, the calendar can show daily quota changes in percentage points.

With multiple providers, **Burn** opens with **Overall** above the individual calendars. Tap **Burn** again to return to the top. **Overall** adds available token counts once per provider per day. Providers that report only credits or percentages stay on their own calendars. **Show breakdown** lists contributing providers and flags missing readings.

**By model** ranks token totals across the Burn history range. Grok Build Billing V2 and Copilot daily reports can include a model on each usage row. Claude, Gemini and Antigravity currently report quota windows.

**Codex** models appear in the same ranking. **≈** marks token estimates. Quotaman divides each day’s profile total in proportion to the reported turns by model, then adds those estimates across the range. A model with 3 of 4 turns on a 1,000-token day gets an estimated 750 tokens. Actual turn lengths vary. The percentage beside the provider is the model’s share of Codex turns on days used for the estimate. The percentage beside the token count is its share of all displayed tokens. Days with tokens but no usable split appear once under **All models**.

Choose **Widget → Daily burn → Add Daily burn widget** or find **Quotaman (Daily burn)** in the launcher. With multiple providers enabled, tap the name to switch between **Overall** and individual providers. Tap the metric to change it. Each copy remembers its own selection. Tap the chart to open that metric in **Burn**. The widget’s **Overall** includes only enabled providers, while the app’s **Overall** includes all monitored providers.

Choose **Widget → Models → Add Model burn widget** or find **Quotaman (Model burn)** in the launcher. It shows ranked bars for the last 91 days of model totals among enabled providers. Choose horizontal or vertical bars for all copies. Each bar uses its provider’s accent color. Tap the widget to open **Burn** at **By model**.

The Burn widget uses soft gray for missing days and a stronger gray for measured zero. Four activity levels use the provider accent or the theme’s primary color for Overall. The strongest shade marks the visible peak range.

Resizing changes the number of days shown while keeping the squares the same size. Short widgets read left to right, ending with today at the bottom right. Taller widgets show up to 13 Monday–Sunday columns. The abbreviation **pp** means percentage points.

Quotaman keeps up to 91 days on this device. The selected day shows the source of the value. **Local tracking** compares the same window across refreshes and assigns the increase to the day of the new reading. GitHub billing reports use UTC dates. Local measurements use the device’s time zone. The first reading sets a baseline. When a reset advances on the same day, the new window’s usage counts from zero. After an overnight reset, this also works when the new window’s length and reset time show it started today. Ambiguous resets, falling counters and gaps over 24 hours skip that comparison. Disconnecting or replacing a connection with an unmatched account clears its local history. Demo activity is simulated separately.

Codex refresh also requests the [profile's daily token totals](https://github.com/openai/codex/blob/main/codex-rs/backend-client/src/types.rs). These use provider dates and may arrive late. A refresh updates the dates returned and preserves other cached dates. If the profile is unavailable, quota tracking continues. The **Quota** tab still shows the five-hour and weekly limits.

Select a day in **Burn → OpenAI Codex** to see **Model activity**. Each bar shows the model’s share of that day’s reported allowance use, combining speeds. Turn counts come from a separate report. Either measure can be missing. **Latest model activity** jumps to the most recent day with data. Only turn counts affect the estimated token split.

### Grok Build

**Grok dashboard** is an experimental alternative to **Device code**. Choose **Providers → Grok Build → Connect → Grok dashboard**. For an existing connection, use **Manage connection → Switch connection method**. Switching methods clears local Grok history and any separate billing link once the new connection returns quota. Device code then needs a new billing link for daily tokens. Dashboard tries to sync automatically. Reauthenticating with the same method keeps the link and history when the account matches.

**Sign in and create key** opens a browser. Approving the [Grok Build SDK login](https://docs.grok.com/build/agents-window/sdk/typescript) creates a user API key named Quotaman for 90 days. This key can run billable agents. Quotaman uses it only for usage reads, encrypts it on the device and requires a new sign-in when it expires. Disconnecting or switching removes the key locally. Revoke old keys in Grok Dashboard → API Keys, including any left after an interrupted setup.

The dashboard method reads [current limits](https://github.com/pingdotgg/t3code/blob/main/packages/provider-cursor/src/server/usageLimits.ts) for Overall, Cursor models and Other models when reported. It tries to sync personal [Billing V2](https://github.com/junhoyeo/tokscale/blob/main/crates/tokscale-cli/src/cursor_billing.rs) items automatically using the dashboard connection.

**Burn → Grok Build → Link Billing V2** adds personal token history to **Device code** and is also available if the dashboard connection cannot retrieve tokens. Approve the [Cursor browser sign-in](https://github.com/vibe-cafe/vibe-usage/blob/main/src/cursor-login.js) for the same personal account. Linking keeps your quota connection and saved history and creates no API key. For device sign-in, Quotaman checks personal IDs or compares the verified xAI email to the Cursor profile locally. The xAI token stays with xAI. Quotaman encrypts the separate billing session on the device and renews it when possible. Use **Manage billing** to sign in again or remove that session.

The first sync checks 91 local dates. Later syncs recheck the last synced day and the previous two days for late items. Quotaman deduplicates billing item IDs across pages and date ranges. It counts prompt, completion, cache read and cache write text tokens for `cursor` and `grok-build` personal usage. Daily totals replace saved counts for the dates returned. Dates missing from the response keep their previous values. Burn labels the source of each saved count. This experimental dashboard endpoint can be unavailable for some accounts. Failed requests leave saved totals and quota access intact.

With **Device code**, **Quota** shows current xAI usage and the next reset when reported. The app requests the older quota format only if the credits response lacks a current allowance.

**Copilot Free** can show chat and code completion balances in **Quota** when GitHub returns the account counters. GitHub’s [personal billing reports](https://docs.github.com/en/rest/billing/usage) cover purchased plans. On Free, **Burn** compares quota readings on this device. The first reading sets the baseline. Use Copilot and refresh again to see changes. A blank day means no comparable readings were available. Zero means no increase was measured. Changing sign-in methods cannot recover usage from before tracking began.

For personally billed Copilot accounts, **Quota** shows monthly totals. If the AI credit report is empty, Quotaman checks the [billing summary and premium request reports](https://docs.github.com/en/rest/billing/usage) in order. It uses the first usable report to avoid double counting. **Burn** imports daily usage in the background, starting with today and working back through 91 UTC dates. Empty days can require a second daily request. Completed days are cached across restarts. After a quota refresh the app checks today again and revisits the two previous days once per UTC day for corrections.

**GitHub daily report** values take precedence over local observations for the same date and metric. Missing values leave cached data intact. An empty report alone does not establish zero usage. Token totals include input and output only when every matching row provides both counts. Cache and image fields are excluded. Gross, billed and discounted AI credits appear separately. Claude Code, Gemini and Antigravity use local tracking. Overlapping limits stay separate. Combined totals can be partial because provider definitions, reporting dates and coverage differ.

## Build and run

Use JDK 25 and Android SDK platform 37.1. Open the repository in Android Studio, or run:

```powershell
.\gradlew.bat :app:assembleDebug :domain:test
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The app runs on Android 8.0 and later, with wallpaper-based dynamic color on Android 12 and later. Choose **Widget → Quota** and select **Standard** or **Battery** to configure and add a quota widget. You can also use the launcher’s widget picker. Set the app order in **Quota → Reorder** when tracking multiple providers. Set a separate home-screen order in **Widget → Reorder providers**.

## Architecture

`domain` owns the quota model, repository contract, and refresh use case. `data` owns provider adapters, demo fixtures, and local storage. `ui` owns the Compose screens, ViewModel, shared UI resources, and Material 3 Expressive theme. `app` wires the modules and owns Glance, WorkManager, and Android notifications.

Choose **Connect** in Providers to see the available sign-in methods. When a provider offers more than one, **Recommended** marks the one that can keep refreshing on its own: a device code when that provider offers one, otherwise sign-in within the app. The phone browser is the fallback when an in-app page is blocked, and a pasted token is last. For an existing connection, **Manage connection** shows its method and last successful refresh and lets you reauthenticate, switch methods when alternatives are available, or disconnect. A replacement must return quota data before it takes over.

Codex, Claude, Gemini, and Antigravity reuse a web session or a public CLI OAuth client. Copilot uses GitHub’s device flow or a personal access token. Those pages and tokens can change without notice, so a saved sign-in can stop returning quota until you connect again.

Tokens and in-app web sessions are encrypted with Android Keystore-backed AES-GCM before they are persisted. Existing encrypted credentials still work, and the app identifies their original sign-in method where possible. Last successful readings stay on-device after a failed refresh and keep their saved status until they are stale. Daily token history that already arrived is saved even when the quota refresh lost its connection. The dashboard and widget use the same model and freshness rules. Readings become stale after 30 minutes or when a reported reset has passed. Enable low-quota alerts and estimated reset reminders separately for each connected provider in Providers. Reset reminders are best effort and depend on a reported or documented reset time. Demo data never schedules notifications.

## Live provider validation

Documentation reviewed December 9, 2026. Signed-in responses still need testing with personal provider accounts.

| Provider | Sign-in, account scope, and documented fields | Android status |
| --- | --- | --- |
| OpenAI Codex | In Providers, choose **Connect → Sign in within app**. ChatGPT opens inside the app. The app stores the session cookie, exchanges it for an access token on each refresh, and reads Codex windows from the usage response. Device code remains available. | Experimental. The session and usage calls are the ones chatgpt.com uses and can change. [Codex usage model](https://github.com/openai/codex/blob/main/codex-rs/codex-backend-openapi-models/src/models/rate_limit_status_payload.rs) |
| Claude Code | In Providers, choose **Connect → Sign in within app** or **Sign in with browser**. Claude’s approval returns to this app through a local callback. The app exchanges that approval for a token, stores the token, refreshes it when it expires, and reads the 5-hour and weekly limits. | Uses Claude Code’s public OAuth client and the usage call Claude Code uses. That call can change. [Claude usage limits](https://support.claude.com/en/articles/11647753-how-do-usage-and-length-limits-work) |
| Gemini | In Providers, choose **Connect → Sign in within app**. Gemini opens inside the app. The app stores the Google session cookies for gemini.google.com and reads the 5-hour and weekly pools from the usage page. | Experimental. The usage query is the one gemini.google.com/usage uses and can change. |
| Google Antigravity | In Providers, choose **Connect → Sign in within app** or **Sign in with browser**. Google’s approval returns to this app through a local callback. The app exchanges that approval for a token, stores the token, refreshes it when it expires, and reads model-group quotas. | Experimental. Uses the public Antigravity CLI OAuth client unless the build overrides it. The quota calls are the ones the Antigravity CLI uses and can change. [Antigravity model quotas](https://antigravity.google/docs/cli/commands/usage/) |
| GitHub Copilot | Choose **Device code** to authorize Quotaman or use a fine-grained personal access token with **Plan: read** for personally billed Copilot plans. The REST report exposes daily and monthly gross, discounted and net credits, and can include input and output token counts. Organization- and enterprise-billed usage require different endpoints and permissions. | The app shows reported quantities and the documented personal allowance reset at midnight UTC on the first of each month. The report omits the account-specific included balance. An empty month still allows importing previous days. The separate Copilot SDK quota RPC requires the Copilot runtime and has no documented Android setup. [GitHub REST billing usage](https://docs.github.com/en/rest/billing/usage?apiVersion=2026-03-10#get-billing-ai-credit-usage-report-for-a-user), [Individual reset schedule](https://docs.github.com/en/copilot/concepts/billing-and-usage/individuals/billing), [Copilot quota RPC](https://docs.github.com/en/copilot/how-tos/copilot-sdk/features/usage-and-billing#account-quota-and-premium-interactions), [Copilot SDK setup](https://docs.github.com/en/copilot/how-tos/copilot-sdk/setup/bundled-cli) |
| Grok Build | Choose **Grok dashboard** for model allowances or **Device code** for current xAI quota. Both support linking personal Billing V2 history in Burn. | Experimental Android adapter using the Grok Build CLI’s device grant and billing endpoint. [Grok Build device sign-in](https://github.com/xai-org/grok-build/blob/main/crates/codegen/xai-grok-login/src/device_code.rs), [Grok Build billing](https://github.com/xai-org/grok-build/blob/main/crates/codegen/xai-grok-shell/src/extensions/billing.rs) |
| Grok Web | Grok website and app plans have their own product usage surfaces. | Evaluated separately. No documented Grok Web balance or reset API was identified for use as a Grok Build data source. [Grok website and apps FAQ](https://docs.grok.com/grok/faq) |

Device-code approval opens the provider's site in a browser-owned Android Custom Tab. Once you approve, Quotaman receives the provider-issued token through the device-code exchange and checks quota access before saving the token. [Android Custom Tabs](https://developer.chrome.com/docs/android/custom-tabs)

OpenAI documents direct Android sign-in with a registered public client and an HTTPS App Link. Its published permissions cover identity and optional ChatGPT-plan inference. Access to Codex quota from that grant remains unverified. GitHub App browser authorization requires a client secret for the code exchange. The GitHub device-code flow uses only the public client ID. [Sign in with ChatGPT on Android](https://developers.openai.com/siwc/native-mobile), [ChatGPT plan usage limitations](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations), [GitHub App user tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)

### Connect Copilot with a device code

1. Open **Providers → GitHub Copilot → Connect → Device code**.
2. Choose **Copy code and open GitHub**. Paste the code and review Quotaman’s request for read-only access to your plan.
3. Approve access and return to Quotaman. The app checks quota or billing access before saving the encrypted credentials.

Quotaman uses the [AI Quotaman GitHub App](https://github.com/apps/ai-quotaman). You don’t need to register an app or enter a client ID.

### Connect Copilot with a personal access token

1. Open **Providers → GitHub Copilot → Connect → Personal access token**. Choose **Create a token on GitHub** to [prefill the token name and Plan permission](https://github.com/settings/personal-access-tokens/new?name=Quotaman&plan=read).
2. Choose your personal account as the resource owner. Leave repository access at **Public repositories**. Under **Account permissions**, verify **Plan → Read-only**. This is the only [permission the personal AI credit report requires](https://docs.github.com/en/rest/billing/usage#get-billing-ai-credit-usage-report-for-a-user).
3. Generate and copy the fine-grained token. In Quotaman tap **Paste**, then **Connect**.

If billing access fails, check the token owner and Plan permission. An empty month means GitHub accepted the request but returned no rows. Compare with [your personal billing dashboard](https://github.com/settings/billing) and check Burn for earlier days. This integration excludes usage billed to an organization or enterprise.

Quotaman also checks GitHub’s undocumented `/copilot_internal/user` endpoint for the plan and remaining quota. GitHub can deny this request independently of billing access. Quota snapshots can be incomplete or stale, especially on credit-based plans. Verify balances under [Billing and licensing → AI usage](https://github.com/settings/billing). Premium request limits are never used as AI credit limits.

### Antigravity sign-in

The debug build uses the public Antigravity CLI OAuth client. Set `ANTIGRAVITY_OAUTH_CLIENT_ID` and `ANTIGRAVITY_OAUTH_CLIENT_SECRET` together as local Gradle properties or environment variables to replace it. Google returns the approval to `http://localhost` on this phone, and the app stores the token with the same Keystore encryption as the other accounts. Paste a code only if the browser shows one. Do not commit a private client secret.

## Icon credits

Provider marks are adapted from [Lobe Icons](https://icons.lobehub.com/) (`@lobehub/icons-static-svg` 1.107.0). Grok Build uses the [Cursor cube](https://icons.lobehub.com/components/cursor/) carried over in the [Grok Build rebrand](https://grok.com/news/cursor-is-now-grok-build). The [LobeHub license](app/src/main/assets/licenses/lobe-icons.txt) is bundled with the app.
