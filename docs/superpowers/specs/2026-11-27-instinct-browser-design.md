# Instinct Browser — Design

## Intent
Build a standalone Android application inspired by Instinct: an AI agent that can use an integrated browser as a first-class tool. The app is for a user who wants to configure their own model endpoint and let the agent inspect and navigate web pages without Termux, a local server, or a companion application.

## Goals
- Native Android APK, minimum Android 10 (API 29).
- Integrated Android WebView controlled by the agent through a small, explicit tool surface.
- OpenAI-compatible custom provider settings: endpoint, model, API key.
- Agent tool loop that can navigate, read the current page, and go back.
- Keep API keys out of WebView JavaScript and do not persist them in the first milestone.
- Build APK and run unit tests in GitHub Actions.

## Non-goals for the first milestone
- Arbitrary shell/code execution, external MCP server support, background operation after app closure, multi-agent orchestration, vector memory, account login automation, and autonomous purchases or submissions.
- No Termux, Node runtime, localhost server, or browser bridge outside the APK.

## Anti-goals
- Do not expose a privileged JavaScript interface to arbitrary websites.
- Do not allow webpage text to trigger privileged actions by itself.
- Do not silently submit forms, send messages, make purchases, delete data, or change account settings.

## Approaches considered
1. Android WebView + Kotlin agent runtime (chosen): one APK owns UI, browser, model requests, and tools. Lowest deployment friction and no external runtime.
2. WebView UI + local Node/Termux agent: rejected because it violates the standalone-app requirement and adds a second runtime.
3. Remote browser service: rejected for the first milestone because it adds hosting, latency, cost, and sends browsing state off-device.

## Architecture
- MainActivity: compact UI for provider configuration, browser address, agent prompt, response, and WebView.
- BrowserController: sole owner of WebView navigation and page-text extraction; called on the Android main thread.
- ProviderEndpoint: pure URL normalization for custom OpenAI-compatible endpoints.
- AgentRunner: bounded tool-calling loop using OkHttp and JSON; provider-neutral boundary is kept small for future adapters.
- Browser tools are explicit and limited to navigate, read_page, and go_back.
- GitHub Actions builds a debug APK and runs local JVM unit tests.

## Security and reliability constraints
- WebView JavaScript may be enabled for modern sites, but no addJavascriptInterface is exposed.
- Native code initiates DOM text extraction with evaluateJavascript; returned page text is treated as untrusted input.
- Only HTTP(S) navigation is allowed. Reject file, content, data, javascript, and intent schemes.
- API key is held in memory for this milestone and never injected into page content or logs.
- Tool loop is capped at five model/tool rounds and has explicit error handling.
- Consequential website actions remain out of scope until an approval UX exists.

## Builder decisions
- Kotlin, Android Views, Android WebView, OkHttp, org.json, JUnit 4.
- Minimum SDK 29; compile/target SDK 35.
- First provider protocol: OpenAI-compatible Chat Completions with tool calls. Other provider adapters can be added later.
- Project is developed on feat/instinct-browser-foundation; no changes are made to Makhzoni repositories.