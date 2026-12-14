# Quotaman

Quotaman helps you decide which AI coding tool to use next. It opens in demo mode with six providers. Turn demo mode off in **Settings** or connect an account to see live data.

- **Quota** shows current limits and reset times. Tap an account to inspect every window and choose which ones appear on its card. The tightest included limit determines readiness even if you hide that window. Stale readings and failed connections count as unknown.
- **Burn** shows usage history for the same accounts in the same order. **View burn history** in quota details jumps to that account’s history. Back returns to its limits.
- **Accounts** manages real connections and notifications, including while demo mode is on. Quotaman supports one connection per provider.

## Daily burn

Starting with 0.2.0, Quotaman installs separately from AI Quota Monitor. Connect your accounts again and add new widgets. Existing data stays in the previous app.

In **Burn**, tap a chip above each account’s calendar to switch metrics. Tap a day or use the arrows to compare the same date across accounts. Each 13-week calendar runs Monday to Sunday in each column. An outline means there is no reading for that metric. A filled neutral square means zero observed change. The strongest color marks the highest range for that window.

The app and widget default to **Activity** for Overall. For individual accounts they prefer today’s tokens, then another metric with a reading today. On Codex and Grok calendars with token history, the **Today** chip reads **Daily** when you select an earlier date. If that date has no token total, the summary shows any measured quota changes in percentage points. The calendar and Overall token counts only include actual token totals. **Latest tokens** jumps to the most recent day with a token count.

With multiple accounts, **Burn** opens with **Overall** above the individual calendars. Tap **Burn** again to return to the top. **Activity** counts each account with observed usage once per day, including accounts that report only credits or percentages. **Total tokens** adds available token counts once per provider per day. **Show breakdown** lists contributing accounts and flags missing readings.

Choose **Widget → Add daily burn widget** or find **Quotaman (Daily burn)** in the launcher. With multiple providers enabled, tap the name to switch between **Overall** and individual providers. Tap the metric to change it. Each copy remembers its own selection. Tap the chart to open that metric in **Burn**. The widget’s **Overall** includes only enabled providers, while the app’s **Overall** includes all monitored accounts.

The Burn widget uses soft gray for missing days and a stronger gray for measured zero. Four activity levels use the account accent or the theme’s primary color for Overall. The strongest shade marks the visible peak range.

Resizing changes the number of days shown while keeping the squares the same size. Short widgets read left to right, ending with today at the bottom right. Taller widgets show up to 13 Monday–Sunday columns. The abbreviation **pp** means percentage points.

Quotaman keeps up to 91 days on this device. The selected day shows the source of the value. **Local tracking** compares the same window across refreshes and assigns the increase to the day of the new reading. Copilot uses UTC billing dates. Other local measurements use the device’s time zone. The first reading sets a baseline. When a reset advances on the same day, the new window’s usage counts from zero. After an overnight reset, this also works when the new window’s length and reset time show it started today. Ambiguous resets, falling counters and gaps over 24 hours skip that comparison. Disconnecting or replacing a connection with an unmatched account clears its local history. Demo activity is simulated separately.

Codex refresh also requests the [profile's daily token totals](https://github.com/openai/codex/blob/main/codex-rs/backend-client/src/types.rs). These use provider dates and may arrive late. A refresh updates the dates returned and preserves other cached dates. If the profile is unavailable, quota tracking continues. The separate five-hour and weekly percentage charts cannot be reconstructed from token counts.

**Burn → Grok Build** shows [billing history](https://github.com/xai-org/grok-build/blob/main/crates/codegen/xai-grok-shell/src/extensions/billing.rs) first. If there are no usable past periods in the last 91 days, Quotaman checks the [older billing format](https://github.com/cogine-ai/OpenUsageCN/blob/main/docs/providers/grok.md) on the same service. Both can be empty. A zero-dollar bill can still include subscription activity. When Grok provides the current period and percentage, Quotaman keeps its most recent observation across resets. The “as of” date identifies a snapshot. A final percentage from Grok takes precedence. Weekly and monthly amounts stay separate from daily activity because they don’t identify individual days. The daily allowance chart starts after two comparable refreshes.

Tap **Open Grok usage** on the Grok Build card to visit the [Grok usage dashboard](https://grok.com/dashboard/usage). Download the personal unified usage CSV for full days, then choose **Import CSV**. The app opens the most recent imported day. Each imported date replaces its previous count and leaves other dates intact. The personal export requires a manual download. The [Analytics API](https://docs.grok.com/build/agents-window/account/teams/analytics-api) covers enterprise teams.

The importer accepts both `cursor` and `grok-build` coding records for the connected personal account. Bot, chat and voice records are excluded. It deduplicates billing items within each file and groups prompt, completion, cache read and cache write text tokens by local date. Only daily totals for the last 91 days are saved. These counts feed **Total tokens** and **Activity**. The app processes the file on the device and keeps no copy.

Quotaman checks the sign-in ID, the [personal billing principal](https://github.com/xai-org/grok-build/blob/main/crates/codegen/xai-grok-login/src/oidc/protocol.rs) and any saved CSV link first. If those checks fail for a single-user export with a consistent **User Email**, Quotaman requests your verified email from [xAI’s UserInfo service](https://auth.x.ai/.well-known/openid-configuration) using the current sign-in. It checks that the profile belongs to the connected account and compares the full addresses locally, ignoring case and surrounding spaces. It neither uploads the CSV nor stores the addresses. Files with multiple users require exactly one direct ID match.

If automatic matching fails, review the reason, masked IDs and dates. Continue only if you downloaded the file from the connected account. **Import once** applies to this file. To skip the prompt for future files from that same user, select **Remember this CSV ID** and **Link and import**. The app saves a hash of the pairing on this device. **Forget CSV account link** removes the pairing and retains your daily totals.

For personally billed Copilot accounts, **Quota** shows monthly totals. If the AI credit report is empty, Quotaman checks the [billing summary and premium request reports](https://docs.github.com/en/rest/billing/usage) in order. It uses the first usable report to avoid double counting. **Burn** imports daily usage in the background, starting with today and working back through 91 UTC dates. Empty days can require a second daily request. Completed days are cached across restarts. After a quota refresh the app checks today again and revisits the two previous days once per UTC day for corrections.

**GitHub daily report** values take precedence over local observations for the same date and metric. Missing values leave cached data intact. An empty report alone does not establish zero usage. Token totals include input and output only when every matching row provides both counts. Cache and image fields are excluded. Gross, billed and discounted AI credits appear separately. Claude Code, Gemini and Antigravity use local tracking. Overlapping limits stay separate. Combined totals can be partial because provider definitions, reporting dates and coverage differ.

## Build and run

Use JDK 25 and Android SDK platform 37.1. Open the repository in Android Studio, or run:

```powershell
.\gradlew.bat :app:assembleDebug :domain:test
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The app runs on Android 8.0 and later, with wallpaper-based dynamic color on Android 12 and later. Add **Quotaman** from the launcher’s widget picker. Set the app order in **Quota → Reorder** when tracking multiple accounts. Set a separate home-screen order in **Widget → Reorder widget providers**.

## Architecture

`domain` owns the quota model, repository contract, and refresh use case. `data` owns provider adapters, demo fixtures, and local storage. `ui` owns the Compose screens, ViewModel, shared UI resources, and Material 3 Expressive theme. `app` wires the modules and owns Glance, WorkManager, and Android notifications.

Choose **Connect** in Accounts to see the available sign-in methods. When a provider offers more than one, **Recommended** marks the one that can keep refreshing on its own: a device code when that provider offers one, otherwise sign-in within the app. The phone browser is the fallback when an in-app page is blocked, and a pasted token is last. For an existing account, **Manage connection** shows its method and last successful refresh and lets you reauthenticate, switch methods when alternatives are available, or disconnect. A replacement must return quota data before it takes over.

Current sign-in is unofficial. Codex, Claude, Gemini, and Antigravity reuse a web session or a public CLI OAuth client, and Copilot uses GitHub’s device flow or a personal access token. Those pages and tokens can change without notice, so a saved sign-in can stop returning quota until you connect again.

Tokens and in-app web sessions are encrypted with Android Keystore-backed AES-GCM before they are persisted. Existing encrypted credentials still work, and the app identifies their original sign-in method where possible. Last successful readings stay on-device and visible after a failed refresh. The dashboard and widget use the same model and freshness rules. Live readings become stale after 30 minutes or when a reported reset has passed. Enable low-quota alerts and estimated reset reminders separately for each connected account in Accounts. Reset reminders are best effort and depend on a reported or documented reset time. Demo data never schedules notifications.

## Live provider validation

Documentation reviewed December 9, 2026. Signed-in responses still need testing with personal provider accounts.

| Provider | Sign-in, account scope, and documented fields | Android status |
| --- | --- | --- |
| OpenAI Codex | In Accounts, choose **Connect → Sign in within app**. ChatGPT opens inside the app. The app stores the session cookie, exchanges it for an access token on each refresh, and reads Codex windows from the usage response. Device code remains available. | Experimental. The session and usage calls are the ones chatgpt.com uses and can change. [Codex usage model](https://github.com/openai/codex/blob/main/codex-rs/codex-backend-openapi-models/src/models/rate_limit_status_payload.rs) |
| Claude Code | In Accounts, choose **Connect → Sign in within app** or **Sign in with browser**. Claude’s approval returns to this app through a local callback. The app exchanges that approval for a token, stores the token, refreshes it when it expires, and reads the 5-hour and weekly limits. | Uses Claude Code’s public OAuth client and the usage call Claude Code uses. That call can change. [Claude usage limits](https://support.claude.com/en/articles/11647753-how-do-usage-and-length-limits-work) |
| Gemini | In Accounts, choose **Connect → Sign in within app**. Gemini opens inside the app. The app stores the Google session cookies for gemini.google.com and reads the 5-hour and weekly pools from the usage page. | Experimental. The usage query is the one gemini.google.com/usage uses and can change. |
| Google Antigravity | In Accounts, choose **Connect → Sign in within app** or **Sign in with browser**. Google’s approval returns to this app through a local callback. The app exchanges that approval for a token, stores the token, refreshes it when it expires, and reads model-group quotas. | Experimental. Uses the public Antigravity CLI OAuth client unless the build overrides it. The quota calls are the ones the Antigravity CLI uses and can change. [Antigravity model quotas](https://antigravity.google/docs/cli/commands/usage/) |
| GitHub Copilot | Fine-grained personal access token with **Plan: read** for personally billed Copilot plans. The REST report exposes daily and monthly gross, discounted and net credits, and can include input and output token counts. Organization- and enterprise-billed usage require different endpoints and permissions. | The app shows reported quantities and the documented personal allowance reset at midnight UTC on the first of each month. The report omits the account-specific included balance. An empty month still allows importing previous days. The separate Copilot SDK quota RPC requires the Copilot runtime and has no documented Android setup. [GitHub REST billing usage](https://docs.github.com/en/rest/billing/usage?apiVersion=2026-03-10#get-billing-ai-credit-usage-report-for-a-user), [Individual reset schedule](https://docs.github.com/en/copilot/concepts/billing-and-usage/individuals/billing), [Copilot quota RPC](https://docs.github.com/en/copilot/how-tos/copilot-sdk/features/usage-and-billing#account-quota-and-premium-interactions), [Copilot SDK setup](https://docs.github.com/en/copilot/how-tos/copilot-sdk/setup/bundled-cli) |
| Grok Build | In Accounts, choose **Connect → Device code** and approve access on xAI’s site. The app shows the remaining included allowance and next reset when reported. | Experimental Android adapter using the Grok Build CLI’s device grant and billing endpoint. [Grok Build device sign-in](https://github.com/xai-org/grok-build/blob/main/crates/codegen/xai-grok-login/src/device_code.rs), [Grok Build billing](https://github.com/xai-org/grok-build/blob/main/crates/codegen/xai-grok-shell/src/extensions/billing.rs) |
| Grok Web | Grok website and app plans have their own product usage surfaces. | Evaluated separately. No documented Grok Web balance or reset API was identified for use as a Grok Build data source. [Grok website and apps FAQ](https://docs.grok.com/grok/faq) |

Device-code approval opens the provider's site in a browser-owned Android Custom Tab. Once you approve, Quotaman receives the provider-issued token through the device-code exchange and checks quota access before saving the token. [Android Custom Tabs](https://developer.chrome.com/docs/android/custom-tabs)

OpenAI documents direct Android sign-in with a registered public client and an HTTPS App Link. Its published permissions cover identity and optional ChatGPT-plan inference. Access to Codex quota from that grant remains unverified. GitHub App browser authorization requires a client secret for the code exchange. The GitHub device-code flow uses only the public client ID. [Sign in with ChatGPT on Android](https://developers.openai.com/siwc/native-mobile), [ChatGPT plan usage limitations](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations), [GitHub App user tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)

### Connect Copilot with a personal access token

Copilot Free can show chat and code completion usage, remaining counts and reset dates when GitHub returns the account counters. Quotaman subtracts the remaining count from the reported limit. It does not assume a fixed Free allowance. An empty billing report alone cannot establish usage or quota.

1. Open **Accounts → GitHub Copilot → Connect → Personal access token**. Choose **Create a token on GitHub** to [prefill the token name and Plan permission](https://github.com/settings/personal-access-tokens/new?name=Quotaman&plan=read).
2. Choose your personal account as the resource owner. Leave repository access at **Public repositories**. Under **Account permissions**, verify **Plan → Read-only**. This is the only [permission the personal AI credit report requires](https://docs.github.com/en/rest/billing/usage#get-billing-ai-credit-usage-report-for-a-user).
3. Generate and copy the fine-grained token. In Quotaman tap **Paste**, then **Connect**.

If billing access fails, check the token owner and Plan permission. An empty month means GitHub accepted the request but returned no rows. Compare with [your personal billing dashboard](https://github.com/settings/billing) and check Burn for earlier days. This integration excludes usage billed to an organization or enterprise.

### Enable GitHub device-code sign-in

1. [Register a GitHub App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app) with **Device Flow** enabled and **Account permissions → Plan → Read-only**. The app needs user authorization and does not need repository permissions.
2. Set `GITHUB_APP_CLIENT_ID` to the app's public **Client ID** as a local Gradle property or environment variable. For the Firebase distribution workflow, set the GitHub repository variable `COPILOT_APP_CLIENT_ID`. Keep the GitHub App client secret out of the Android build. GitHub supports [refreshing device-flow tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens#refreshing-a-user-access-token-with-a-refresh-token) using the public ID.
3. In Quotaman, open **Accounts → GitHub Copilot → Connect → Device code**. Copy the one-time approval code and open GitHub using the button. Paste the code, approve access, and return to the app. The app validates the billing report before saving the encrypted credentials.

Builds without a GitHub App client ID show **Personal access token** as the only option. Quotaman also checks GitHub’s undocumented `/copilot_internal/user` endpoint for the plan and remaining quota. GitHub can deny this request independently of billing access. Quota snapshots can be incomplete or stale, especially on credit-based plans. Verify balances under [Billing and licensing → AI usage](https://github.com/settings/billing). Premium request limits are never used as AI credit limits.

### Antigravity sign-in

The debug build uses the public Antigravity CLI OAuth client. Set `ANTIGRAVITY_OAUTH_CLIENT_ID` and `ANTIGRAVITY_OAUTH_CLIENT_SECRET` together as local Gradle properties or environment variables to replace it. Google returns the approval to `http://localhost` on this phone, and the app stores the token with the same Keystore encryption as the other accounts. Paste a code only if the browser shows one. Do not commit a private client secret.

## Icon credits

Provider marks are adapted from [Lobe Icons](https://icons.lobehub.com/) (`@lobehub/icons-static-svg` 1.107.0). Grok Build uses the [Cursor cube](https://icons.lobehub.com/components/cursor/) carried over in the [Grok Build rebrand](https://grok.com/news/cursor-is-now-grok-build). The [LobeHub license](app/src/main/assets/licenses/lobe-icons.txt) is bundled with the app.
