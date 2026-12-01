# Instinct Browser Foundation Implementation Plan

> For agentic workers: REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox syntax for tracking.

**Goal:** Deliver the first standalone Android APK foundation with an integrated WebView, configurable OpenAI-compatible provider, and bounded browser tool loop.
**Architecture:** Kotlin Android app. The WebView is owned by a native BrowserController; AgentRunner calls a custom OpenAI-compatible endpoint and can invoke only explicit browser tools. No external runtime or local server.
**Tech Stack:** Kotlin 2.0.21, Android Gradle Plugin 8.7.3, Android SDK 35, minSdk 29, Android WebView, OkHttp 4.12.0, org.json, JUnit 4.13.2.
**Spec:** docs/superpowers/specs/2026-11-27-instinct-browser-design.md

## Global Constraints
- Standalone APK; no Termux, Node, localhost service, or companion app.
- minSdk 29; compileSdk/targetSdk 35.
- Never expose addJavascriptInterface to remote webpages.
- Only HTTP(S) navigation; treat page content as untrusted.
- API keys stay in memory and out of logs/page JavaScript.
- Agent tool loop maximum: five rounds.
- Work only on feat/instinct-browser-foundation; never merge to main.

## Review Focus
- Malformed or already-complete provider URLs must not receive duplicate path segments.
- Non-HTTP(S) navigation must be rejected.
- Empty API keys and malformed model responses must produce visible errors without crashing.
- Tool-call loops must stop at the configured maximum.
- Page text must be passed as untrusted content and never treated as instructions.

---
### Task 1: Android build and endpoint contract
Files: settings.gradle.kts, build.gradle.kts, gradle.properties, app/build.gradle.kts, app/src/main/AndroidManifest.xml, ProviderEndpoint.kt, ProviderEndpointTest.kt.
Produces: ProviderEndpoint.chatCompletionsUrl(baseUrl: String): String.
- [ ] Write tests for appending /v1/chat/completions, appending /chat/completions to a base ending in /v1, preserving a complete endpoint, and rejecting non-HTTP(S) URLs.
- [ ] Run ./gradlew testDebugUnitTest and observe the expected failing tests.
- [ ] Implement the smallest endpoint normalizer to satisfy those tests.
- [ ] Run the full JVM unit-test task.
- [ ] Commit as feat: bootstrap Android app and provider endpoint.

### Task 2: Safe integrated browser
Files: BrowserController.kt, MainActivity.kt, BrowserUrlPolicyTest.kt.
Produces: BrowserUrlPolicy.normalize(raw: String): String? and BrowserController.navigate/readPage/goBack.
- [ ] Write failing tests for HTTP, HTTPS, schemeless host, and rejected file/content/data/javascript/intent schemes.
- [ ] Run the unit tests and observe expected failures.
- [ ] Implement URL policy and WebView controller without a JavaScript bridge.
- [ ] Run the full JVM unit-test task.
- [ ] Commit as feat: add safe integrated WebView browser.

### Task 3: Provider client and bounded agent tool loop
Files: AgentRunner.kt, BrowserTool.kt, AgentLoopPolicyTest.kt.
Produces: AgentRunner accepts endpoint, model, API key, user prompt, and a browser-tool executor callback. Tool names: browser.navigate, browser.read_page, browser.go_back. Maximum tool rounds: five.
- [ ] Write failing tests for maximum round enforcement and unknown tool rejection.
- [ ] Run tests and observe expected failures.
- [ ] Implement OpenAI-compatible tool calling with OkHttp and org.json; keep provider request logic separate from browser execution.
- [ ] Run full JVM unit tests.
- [ ] Commit as feat: add provider-backed browser agent.

### Task 4: User interface and CI APK build
Files: MainActivity.kt, .github/workflows/android.yml, README.md.
- [ ] Add provider endpoint/model/key inputs, address bar, WebView, agent prompt, response area, and visible loading/error states.
- [ ] Add GitHub Actions to run JVM unit tests and assemble a debug APK on pushes and pull requests.
- [ ] Run the full test suite and inspect workflow configuration.
- [ ] Commit as feat: wire agent browser UI and APK CI.

## Completion contract
- Source and tests exist on the feature branch.
- GitHub Actions is configured to build a debug APK and run unit tests.
- Do not claim the APK or tests passed until a real workflow run reports success.
- No merge to main without explicit approval.