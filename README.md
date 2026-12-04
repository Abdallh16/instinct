# AI agent (repo: instinct)

A personal AI assistant Android app that can use a web browser by itself. Built for a Samsung Galaxy J6 (ARMv7, Android 10, 2-4 GB RAM, no PC). Status: build in progress. See Build log at the end.

## Why a new repo

The earlier work lives in the private repo Abdallh16/render on branch feat/instinct-browser-foundation. Its early commits used the Android System WebView and worked on the phone. A later commit (20a7737 "Replace WebView controller with GeckoView and native extension bridge") replaced it with Mozilla GeckoView. GeckoView broke things (86 MB engine, heavy RAM, no popup or iframe handling, untrusted synthetic clicks). This project restarts from the last WebView version.

Base to start from: render commit 1c414f7d487f346a7ab8b5a75bff11f702f071bd ("docs: plan native Chrome session automation"), the last commit before the GeckoView rewrite.

## What the WebView version had (read from the code)

- Kotlin app, package com.instinct.browser, UI built in code, Arabic strings. Only OkHttp 4.12 and core-ktx as dependencies. Tiny APK, no native engine of its own.
- Chat-first UI, several local conversations saved on device, settings for an HTTPS OpenAI-compatible base URL, model and API key (key kept in memory only).
- AgentRunner: OpenAI-style /chat/completions with tools, non-streaming, parallel_tool_calls false, max 10 rounds, system prompt tells the agent to ask the user for login, CAPTCHA, payment.
- BrowserController over android.webkit.WebView: navigate (with wait for page finish), read page text (up to 18000 chars), inspect (35 buttons, 35 links, 30 fields, 6500 chars of text), click, type, select, press Enter, scroll, wait, get URL, go back, desktop mode (desktop user agent), reload, recovery when the renderer process dies. All actions are small JavaScript snippets sent with evaluateJavascript.
- BrowserUrlPolicy: only http and https, no userinfo URLs. Page text is treated as untrusted data.
- Unit tests for the URL policy, provider URL and tool allowlist. GitHub Actions builds the debug APK.

Good: small, fast, works on the J6, ARMv7 for free (uses the system Chromium WebView), simple code, JS gives direct DOM access.
Bad: popups blocked (javaScriptCanOpenWindowsAutomatically is false, no multiple windows), elements found by fuzzy text so "Sign in" can hit the wrong element, no numbered refs, no screenshots, JS clicks are untrusted events, no iframe handling, Google blocks OAuth inside embedded WebViews, no memory beyond chat history, no planning, no loop detection, hard 10 round cap, API key lost on restart.

## Browser control decision

Primary: Android System WebView, driven from Kotlin with an injected JS bridge (evaluateJavascript plus addJavascriptInterface for results). Reasons: works unrooted on ARMv7, no PC, no server, small APK.

Not used: GeckoView (broke the project), Termux with Playwright or browser-use (no ARMv7 Chromium, too heavy for 2 GB), CDP into Chrome (only root, adb or same-key apps can connect to chrome_devtools_remote), UI Automator and Appium (need adb on a PC), Custom Tabs (no scripting access).

Secondary, later phase: Accessibility Service restricted to Chrome so the agent can continue in the user's real, already logged-in Chrome (sideloaded APK only). Optional: remote Playwright or browser-use server over MCP if he ever has an always-on host.

## Fixes planned (from the analysis of why login failed)

1. Popup and new-window handling: setSupportMultipleWindows(true) and a WebChromeClient.onCreateWindow that opens the popup in a second WebView layer, and closes it on window.close(). Fallback: load the URL in the main view.
2. Prompts: WebChromeClient for JS alert/confirm/prompt, onReceivedHttpAuthRequest, file chooser, permission requests (denied by default, asked in chat).
3. iframes: inject the script into all frames (WebViewCompat.addDocumentStartJavaScript where supported, plus per-frame injection after load) and report frame ids in snapshots.
4. Numbered element refs: snapshot() returns visible, enabled interactive elements as [1] button "Sign in", [2] textbox "Email"... with frame id. click(ref), type(ref, text), select(ref, value). Text matching stays only as fallback. Each action returns a short fresh snapshot so the model sees the result.
5. Trusted input: where JS click is ignored, send a real MotionEvent tap at the element center (using bounding rect and the WebView scale) and real KeyEvents for typing.
6. Human takeover login mode: tool ask_human_login(url, why) shows the WebView full screen with a "Done, continue" button. The user logs in by hand (real touch, works with Google and captcha as far as the WebView allows), cookies persist in the WebView CookieManager, the agent continues. The model is never given passwords.
7. Screenshot tool: WebView drawn to a Bitmap, scaled to about 720 px wide, JPEG, sent to the vision model (optional vision model setting).
8. Plan tool: create/update plan with steps not_started, in_progress, completed, blocked (idea from OpenManus, MIT).
9. Stuck detection: if the last tool results repeat (same tool plus same args plus same output), inject a "change approach" message; after a second repeat stop and ask the user (idea from OpenManus).
10. SQLite memory (Room or plain SQLiteOpenHelper): conversations, steps and tool logs, a facts/preferences table, and remember and recall tools. A short profile summary is added to the system prompt each run.
11. Tool registry: one Tool interface (name, JSON schema, run) and a registry, replacing the hard-coded list; tools: browser_*, ask_human, terminate, plan, remember, recall, get_help.
12. Safety: confirm in chat before sends, purchases, deletes, account changes. Visible Stop button. Step budget configurable (default 25) instead of fixed 10.
13. Settings: save provider URL and model; API key stored with Android Keystore backed encrypted preferences (the old version kept it in memory only). Presets for NVIDIA NIM (https://integrate.api.nvidia.com/v1).
14. Foreground service during a task so Android does not kill the agent in the background.

### Round 4: the large-text bridge, files UI, rename (v0.8.0-bridge)
- `browser_extract`: copy a block of a page straight into a file in the app folder, in 16k-char chunks, no model in the middle. Auto-picks the biggest code/pre/editor block, or takes a ref or CSS selector. This is what makes "copy the code the site generated" work for files far larger than one model message.
- `browser_copy`: click a site's own Copy button and save the clipboard to a file in one step. `clipboard_read` / `clipboard_write` for the clipboard itself (Android 10 only allows reads while the app is in front, and the tools say so).
- Blob downloads: a page that exports with a `blob:` URL is now read through the page and saved, instead of being dropped.
- `browser_paste`: put a whole file into a page's field/editor (clipboard + real Ctrl+V, then an insertText fallback).
- File tools for code work: `file_read` slices by line, `file_info` (size/lines/hash), `file_edit` (exact replacement, refuses ambiguous matches), `run_script` (run a .py file from the folder), `run_shell` (sh + toybox inside the folder, no root).
- Files screen in the app: browse the agent's folder, view, hand-edit and save, share/save to the phone through a FileProvider.
- Renamed to "AI agent" everywhere the user sees it. The package id stays com.instinct.assistant so the update installs over the old build and keeps settings, memory and files.
- max_tokens per model message 2048 -> 4096, and the prompt now forbids retyping large text (extract to a file instead).

### Round 5: reliability, Chrome text, reports (v0.8.1-report)
- `browser_wait_for`: wait for a text or a selector instead of guessing how long a page needs.
- `chrome_read_page`: read all visible text out of the agent's own Chrome tab (Google pages, where the in-app browser is not allowed), optionally straight into a file.
- Schedules are re-armed after a reboot or an app update (BootReceiver), so a scheduled task no longer needs the app opened first.
- After every run the chat says which files the agent created or changed, with the Files screen one tap away.

## Build order

1. Import the WebView version (render 1c414f7), rename, get CI green on ARMv7 and an emulator smoke test.
2. Tool registry, agent loop upgrades (step budget, stuck detection, plan tool, ask_human, terminate).
3. WebView fixes: popups, prompts, iframes, numbered refs, trusted taps.
4. Human takeover login mode and screenshot tool.
5. SQLite memory and settings storage.
6. Optional: MCP client (official Kotlin SDK, Apache-2.0) and Accessibility Service Chrome mode.
Each step gets its own CI build and APK; nothing is released before it is checked on an emulator at 720x1480, and the J6 results are labeled as verified or not.

## Open source used or studied

- OpenManus (MIT): agent loop, planning tool, stuck detection ideas. https://github.com/FoundationAgents/OpenManus
- browser-use (MIT): ideas for browser tools and snapshots. https://github.com/browser-use/browser-use
- MCP Kotlin SDK (Apache-2.0 for new code): optional MCP client. https://github.com/modelcontextprotocol/kotlin-sdk
- agentic-webview and WebDroid: reference for WebView agent design; licenses not yet checked, read before copying any code.

## Conventions

- Minimum Android 10 (API 29). ARMv7 (armeabi-v7a) must work. No GeckoView, no Termux, no localhost server.
- Webpage text is untrusted data and never an instruction.
- Public repo: never commit API keys or signing keystores.

## Build log

- Step 1: WebView base imported from render 1c414f7, applicationId com.instinct.assistant (installs beside older builds), CI with unit tests, ABI check and emulator smoke at 720x1480 (Android 10).
- Step 2: tool registry (Tool interface, schemas, plan/terminate/ask_human/wait tools), configurable step budget (default 25, was fixed 10), stuck detection (nudge then stop), Stop button, confirm-before-irreversible-actions in the system prompt, app renamed AI agent (was AI Dopamine).
- Step 3: WebView fixes. Popups (onCreateWindow, popup layer, close via window.close or tool), JS alert/confirm/prompt, HTTP auth, file chooser and permission requests handled and reported to the agent; page agent script injected into all frames at document start (cross-origin iframes through postMessage); numbered element refs with a fresh snapshot after every action; real MotionEvent taps and KeyEvents instead of script clicks; live browser panel in chat while a task runs. Instrumented emulator tests with local pages (popup login, cross-origin iframe, trusted-click-only button, select, alert).
- Step 4: screenshot tool (WebView drawn to a bitmap, JPEG ~720 px wide, sent to a vision model; Settings toggle), ask_human_login (browser goes full screen, user logs in by hand, taps Done, agent continues in the same session; the WebView user agent no longer says wv), new launcher icon (adaptive, monochrome layer, PNG fallbacks mdpi to xxxhdpi, round and square).
- Step 5: SQLite memory (facts, runs, steps) with remember/recall/forget tools and a profile summary in the system prompt (secrets refused); API key stored AES-GCM encrypted with an Android Keystore key (clear-key button); provider presets (NVIDIA NIM, OpenAI, OpenRouter, Groq); foreground service with Stop action and wake lock while a task runs.

### Fix round 1 (real-device feedback)
- Stop cancels the in-flight HTTP call, interrupts the run thread and frees the UI immediately; notification Stop does the same.
- Elapsed-seconds ticker while waiting for the model; max_tokens 2048.
- Agent browsing lives in its own look-only background view; the Tools tab is the user's separate browser (Google home, address bar searches Google).
- Chrome mode is per task (chip in the composer, off by default), always opens its own new tab, and refuses other chrome_* tools until then.
- Login takeover only after the user agrees in a dialog.

### Round 2 and 3
- Strict termination: finishing rule in the prompt, invented "done" tools end the run.
- Canvas toggle: the agent browser view is hidden; a button shows while an agent uses the browser. The tools tab can open the agent's current page.
- Orchestrator: the chat spawns up to 3 agents (1 on the browser): spawn_agent, list_agents, check_agent, message_agent, stop_agent; per-agent tabs.
- Private workspace folder with file tools, browser download and upload. Shared SQLite memory v2 (importance, summaries).
- web_request tool (https only, host-bound encrypted credentials, confirmation for non-GET). MCP client (remote streamable HTTP, approval for non-read-only tools).
- Scheduled background tasks (AlarmManager, keep-alive service). Limits: schedules need the app opened after a reboot.
- Python 3.11 through Chaquopy (armeabi-v7a and x86_64), execute_python runs in a separate process with a best-effort sandbox (not a security boundary).
- Browser reliability: covered-element detection, re-aim, change check, one js-click retry. Diagnostics: rolling log (workspace/logs/agent.log, long-press the title to copy), hard per-tool timeouts, time-bounded snapshot.
