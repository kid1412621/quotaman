# Quotaman

Quotaman helps you decide which AI coding tool to use next. Check remaining allowances, compare reset times, and see how fast you use each quota. It opens in demo mode with six providers, multiple quota windows, and examples of healthy, low, exhausted, and stale readings. Tap a provider to see its individual windows. Accounts manages provider connections. Preferences controls demo mode, and Widget controls which providers appear on the launcher.

## Daily burn

Starting with 0.2.0, Quotaman installs separately from AI Quota Monitor. Connect your accounts again and add new widgets. Existing data stays in the previous app.

Choose **Widget → Add daily burn widget** or find **Quotaman (Daily burn)** in the launcher. Tap the provider or window to cycle through available choices. Each copy remembers its own selection. Resize to show 7–13 weeks. Tap the chart to open the provider. The abbreviation **pp** means percentage points.

Tap a provider on the dashboard and choose a quota window. The 13-week calendar runs Monday to Sunday in each column. Tap a day or use the arrows to see its value. An outline means no comparable readings. A filled neutral square means zero observed change. The strongest color marks the highest range for that window.

Quotaman keeps up to 91 days of daily changes on this device. Each successful refresh compares the same window with the previous reading and assigns the increase to the local day of the new reading. The first reading sets a baseline. Known resets, falling counters and gaps over 24 hours skip that comparison. Delayed reports, missed refreshes and rolling windows can shift or hide activity. Disconnecting or replacing a connection clears its history. Demo activity is simulated separately.

Copilot shows observed changes in monthly input plus output tokens when every matching row provides both counts. Cache and image fields are excluded. Credits have a separate view. Other providers show percentage points of quota consumed. Overlapping limits are kept separate.

## Build and run

Use JDK 25 and Android SDK platform 37.1. Open the repository in Android Studio, or run:

```powershell
.\gradlew.bat :app:assembleDebug :domain:test
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The app runs on Android 8.0 and later, with wallpaper-based dynamic color on Android 12 and later. Add **Quotaman** from the launcher’s widget picker. Set the dashboard and account order in **Accounts → Reorder app providers**. Set a separate home-screen order in **Widget → Reorder widget providers**.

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
| GitHub Copilot | Fine-grained personal access token with **Plan: read** for personally billed Copilot plans. The REST report exposes monthly gross, discounted and net credits, and can include input and output token counts. Organization- and enterprise-billed usage require different endpoints and permissions. | Partial adapter. The mobile app can request the billing report and shows reported quantities and the documented personal allowance reset at midnight UTC on the first of each month. The report omits the account-specific included balance. Empty reports are treated as unavailable. The separate Copilot SDK quota RPC requires the Copilot runtime and has no documented Android setup. [GitHub REST billing usage](https://docs.github.com/en/rest/billing/usage?apiVersion=2026-03-10#get-billing-ai-credit-usage-report-for-a-user), [Individual reset schedule](https://docs.github.com/en/copilot/concepts/billing-and-usage/individuals/billing), [Copilot quota RPC](https://docs.github.com/en/copilot/how-tos/copilot-sdk/features/usage-and-billing#account-quota-and-premium-interactions), [Copilot SDK setup](https://docs.github.com/en/copilot/how-tos/copilot-sdk/setup/bundled-cli) |
| Grok Build | In Accounts, choose **Connect → Device code** and approve access on xAI’s site. The app shows the remaining included allowance and next reset when reported. | Experimental Android adapter using the Grok Build CLI’s device grant and billing endpoint. [Grok Build device sign-in](https://github.com/xai-org/grok-build/blob/main/crates/codegen/xai-grok-login/src/device_code.rs), [Grok Build billing](https://github.com/xai-org/grok-build/blob/main/crates/codegen/xai-grok-shell/src/extensions/billing.rs) |
| Grok Web | Grok website and app plans have their own product usage surfaces. | Evaluated separately. No documented Grok Web balance or reset API was identified for use as a Grok Build data source. [Grok website and apps FAQ](https://docs.grok.com/grok/faq) |

Device-code approval opens the provider's site in a browser-owned Android Custom Tab. Once you approve, Quotaman receives the provider-issued token through the device-code exchange and checks quota access before saving the token. [Android Custom Tabs](https://developer.chrome.com/docs/android/custom-tabs)

OpenAI documents direct Android sign-in with a registered public client and an HTTPS App Link. Its published permissions cover identity and optional ChatGPT-plan inference. Access to Codex quota from that grant remains unverified. GitHub App browser authorization requires a client secret for the code exchange. The GitHub device-code flow uses only the public client ID. [Sign in with ChatGPT on Android](https://developers.openai.com/siwc/native-mobile), [ChatGPT plan usage limitations](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations), [GitHub App user tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)

### Enable GitHub device-code sign-in

1. [Register a GitHub App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app) with **Device Flow** enabled and **Account permissions → Plan → Read-only**. The app needs user authorization and does not need repository permissions.
2. Set `GITHUB_APP_CLIENT_ID` to the app's public **Client ID** as a local Gradle property or environment variable. For the Firebase distribution workflow, set the GitHub repository variable `COPILOT_APP_CLIENT_ID`. Keep the GitHub App client secret out of the Android build. GitHub supports [refreshing device-flow tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens#refreshing-a-user-access-token-with-a-refresh-token) using the public ID.
3. In Quotaman, open **Accounts → GitHub Copilot → Connect → Device code**. Copy the one-time approval code and open GitHub using the button. Paste the code, approve access, and return to the app. The app validates the billing report before saving the encrypted credentials.

Fine-grained personal access tokens with **Plan: read** are available through the same account screen. Builds without a GitHub App client ID show **Personal access token** as the only option in the picker. The personal billing report does not identify a Copilot subscription tier. If the account has no report rows, its live metrics are unavailable.

### Antigravity sign-in

The debug build uses the public Antigravity CLI OAuth client. Set `ANTIGRAVITY_OAUTH_CLIENT_ID` and `ANTIGRAVITY_OAUTH_CLIENT_SECRET` together as local Gradle properties or environment variables to replace it. Google returns the approval to `http://localhost` on this phone, and the app stores the token with the same Keystore encryption as the other accounts. Paste a code only if the browser shows one. Do not commit a private client secret.

## Icon credits

Provider marks are adapted from [Lobe Icons](https://icons.lobehub.com/) (`@lobehub/icons-static-svg` 1.107.0). Grok Build uses the [Cursor cube](https://icons.lobehub.com/components/cursor/) carried over in the [Grok Build rebrand](https://grok.com/news/cursor-is-now-grok-build). The [LobeHub license](app/src/main/assets/licenses/lobe-icons.txt) is bundled with the app.
