# AI Quota Monitor

An Android app for checking AI coding allowances. It opens in demo mode with five providers, multiple quota windows, and examples of healthy, low, exhausted, and stale readings. Tap a provider to see its individual windows. Accounts manages provider connections. Preferences controls demo mode, and Widget controls which providers appear on the launcher.

## Build and run

Use JDK 25 and Android SDK platform 37.1. Open the repository in Android Studio, or run:

```powershell
.\gradlew.bat :app:assembleDebug :domain:test
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The app runs on Android 8.0 and later, with wallpaper-based dynamic color on Android 12 and later. Add **AI Quota Monitor** from the launcher’s widget picker. Set the dashboard and account order in **Accounts → Reorder app providers**. Set a separate home-screen order in **Widget → Reorder widget providers**.

## Architecture

`domain` owns the quota model, repository contract, and refresh use case. `data` owns provider adapters, demo fixtures, and local storage. `presentation` depends on the domain and uses `design-system` for Material 3 Expressive theming. `app` wires the modules and owns Glance, WorkManager, and Android notifications.

Choose **Connect** in Accounts to see the available sign-in methods. For an existing account, **Manage connection** shows its method and last successful refresh and lets you reauthenticate, switch methods when alternatives are available, or disconnect. A replacement must return quota data before it takes over.

Tokens are encrypted with Android Keystore-backed AES-GCM before they are persisted. Existing encrypted credentials still work, and the app identifies their original sign-in method where possible. Last successful readings stay on-device and visible after a failed refresh. The dashboard and widget use the same model and freshness rules. Live readings become stale after 30 minutes or when a reported reset has passed. Enable low-quota alerts and estimated reset reminders separately for each connected account in Accounts. Reset reminders are best effort and depend on a reported or documented reset time. Demo data never schedules notifications.

## Live provider validation

Documentation reviewed December 9, 2026. Signed-in responses still need testing with personal provider accounts.

| Provider | Sign-in, account scope, and documented fields | Android status |
| --- | --- | --- |
| OpenAI Codex | In Accounts, choose **Connect → Device code** and approve the short code in the browser. Enable device-code sign-in in your ChatGPT security settings first if prompted. The app reads primary, secondary, and named quota windows, percentages, reset timestamps, and recognized subscription tiers from the usage response's `plan_type` field. | Experimental Android adapter based on the open-source Codex client's device sign-in and usage service. These service endpoints can change, and signed-in usage has not been verified with a personal account. [Codex sign-in flow](https://github.com/openai/codex/blob/main/codex-rs/login/src/device_code_auth.rs), [Codex usage model](https://github.com/openai/codex/blob/main/codex-rs/codex-backend-openapi-models/src/models/rate_limit_status_payload.rs) |
| Claude Code | Claude subscription sign-in. Usage settings expose shared session and weekly windows for eligible plans and model-specific weekly limits where applicable. Enterprise usage differs by seat and plan. | External usage page. Anthropic restricts Claude subscription sign-in and session-token storage for third-party apps. [Anthropic credential policy](https://code.claude.com/docs/en/legal-and-compliance#authentication-and-credential-use) [Claude Code plan access](https://support.claude.com/en/articles/11145838-use-claude-code-with-your-pro-max-or-ultra-plan), [Claude usage limits](https://support.claude.com/en/articles/11647753-how-do-usage-and-length-limits-work) |
| Google Antigravity | Google sign-in in Antigravity. The official CLI’s `agy usage --json` reports model group, limit, remaining percentage or count, and reset time for supported authenticated accounts. Gemini API key users get separate API usage. | External instructions. The documented machine-readable command requires the Antigravity CLI. Google bars reuse of Antigravity credentials outside its official runtime and blocks OAuth in embedded user agents. [Antigravity FAQ](https://antigravity.google/docs/faq/), [Google OAuth policy](https://developers.google.com/identity/protocols/oauth2/policies) [Antigravity model quotas](https://antigravity.google/docs/cli/commands/usage/) |
| GitHub Copilot | Fine-grained personal access token with **Plan: read** for personally billed Copilot plans. The REST report exposes monthly credit usage and gross, discounted, and net quantities. Organization- and enterprise-billed usage require different endpoints and permissions. | Partial adapter. The mobile app can request the billing report and shows reported quantities and the documented personal allowance reset at midnight UTC on the first of each month. The report omits the account-specific included balance. Empty reports are treated as unavailable. The separate Copilot SDK quota RPC requires the Copilot runtime and has no documented Android setup. [GitHub REST billing usage](https://docs.github.com/en/rest/billing/usage?apiVersion=2026-03-10#get-billing-ai-credit-usage-report-for-a-user), [Individual reset schedule](https://docs.github.com/en/copilot/concepts/billing-and-usage/individuals/billing), [Copilot quota RPC](https://docs.github.com/en/copilot/how-tos/copilot-sdk/features/usage-and-billing#account-quota-and-premium-interactions), [Copilot SDK setup](https://docs.github.com/en/copilot/how-tos/copilot-sdk/setup/bundled-cli) |
| Grok Build | Browser or device-code sign-in in Grok Build. The CLI and Agents Window report usage for eligible Grok plans. | External dashboard. Grok Build OAuth requires partner access and a server-side client secret. The documented usage and analytics APIs cover enterprise teams. An authorized WebView session and a background API for personal quota remain unverified. [Grok Build OAuth](https://docs.grok.com/build/agents-window/security/oauth-applications), [Grok Build APIs](https://docs.grok.com/build/agents-window/api) [Grok Build sign-in and usage](https://docs.grok.com/build/overview), [Grok Build limits](https://docs.grok.com/build/agents-window/help/models-and-usage/usage-limits) |
| Grok Web | Grok website and app plans have their own product usage surfaces. | Evaluated separately. No documented Grok Web balance or reset API was identified for use as a Grok Build data source. [Grok website and apps FAQ](https://docs.grok.com/grok/faq) |

Device-code approval opens the provider's site in a browser-owned Android Custom Tab. Once you approve, AI Quota Monitor receives the provider-issued token through the device-code exchange and checks quota access before saving the token. [Android Custom Tabs](https://developer.chrome.com/docs/android/custom-tabs)

OpenAI documents direct Android sign-in with a registered public client and an HTTPS App Link. Its published permissions cover identity and optional ChatGPT-plan inference. Access to Codex quota from that grant remains unverified. GitHub App browser authorization requires a client secret for the code exchange. The GitHub device-code flow uses only the public client ID. [Sign in with ChatGPT on Android](https://developers.openai.com/siwc/native-mobile), [ChatGPT plan usage limitations](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations), [GitHub App user tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app)

### Enable GitHub device-code sign-in

1. [Register a GitHub App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app) with **Device Flow** enabled and **Account permissions → Plan → Read-only**. The app needs user authorization and does not need repository permissions.
2. Set `GITHUB_APP_CLIENT_ID` to the app's public **Client ID** as a local Gradle property or environment variable. For the Firebase distribution workflow, set the GitHub repository variable `COPILOT_APP_CLIENT_ID`. Keep the GitHub App client secret out of the Android build. GitHub supports [refreshing device-flow tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/refreshing-user-access-tokens#refreshing-a-user-access-token-with-a-refresh-token) using the public ID.
3. In AI Quota Monitor, open **Accounts → GitHub Copilot → Connect → Device code**. Copy the one-time approval code and open GitHub using the button. Paste the code, approve access, and return to the app. The app validates the billing report before saving the encrypted credentials.

Fine-grained personal access tokens with **Plan: read** are available through the same account screen. Builds without a GitHub App client ID show **Personal access token** as the only option in the picker. The personal billing report does not identify a Copilot subscription tier. If the account has no report rows, its live metrics are unavailable.

## Icon credits

Provider marks are adapted from [Lobe Icons](https://icons.lobehub.com/) (`@lobehub/icons-static-svg` 1.107.0). Grok Build uses the [Cursor cube](https://icons.lobehub.com/components/cursor/) carried over in the [Grok Build rebrand](https://grok.com/news/cursor-is-now-grok-build). The [LobeHub license](app/src/main/assets/licenses/lobe-icons.txt) is bundled with the app.
