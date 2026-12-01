# Instinct Native Chrome Control — Research & Implementation Plan

Date: 2026-11-27
Target branch: `feat/instinct-browser-foundation`
Scope: Instinct Android app only. Do not modify مخزوني.

## Goal

Let the user sign in through the real Chrome app (including Google OAuth) and let Instinct continue a user-requested browser task in that same Chrome profile/session, without Termux, Node, a PC, a cloud browser, or cookie export.

## Research decision

Use a narrow, explicitly user-enabled Android `AccessibilityService` to observe and operate Chrome's visible UI. Keep the existing embedded WebView + DOM tools as the default fast mode for sites that work there. Add a second "Chrome session" mode for sign-in-sensitive and compatibility cases.

Google blocks OAuth in embedded WebViews and recommends supported native sign-in or external browser flows. Chrome Custom Tabs can complete authentication but does not expose full page automation to the host app. Playwright's Android support is experimental and requires ADB plus Chrome flags, so it is not a standalone phone-only route. A local accessibility bridge is the most practical no-PC/no-Termux option, with limitations on complex canvas/cross-origin content.

## Proposed architecture

1. **ChromeSessionController** — opens a URL in the installed Chrome package, tracks requested task/session state, and exposes commands to the agent.
2. **InstinctAccessibilityService** — declared in the manifest, enabled only by the user in Android Settings, restricted to Chrome package(s), and collects a compact accessibility tree (visible text, descriptions, role/class, clickable/editable/scrollable state, bounds).
3. **Action executor** — supports inspect/read, click, set text, scroll, back, enter, and bounded gesture fallback. Prefer semantic node actions; use coordinate gestures only when the tree cannot represent a control and the user has enabled screen interaction.
4. **Task bridge** — a local in-process command/result queue between AgentRunner and the service. No open localhost server, no exported unauthenticated command endpoint, no arbitrary JavaScript bridge.
5. **Foreground task notification** — while controlling Chrome, show a persistent notification with Stop and Return to Instinct actions. User can stop the agent or disable the service at any time.
6. **Optional screen understanding** — Android 10 requires a user-approved MediaProjection session for screenshot capture. Keep it optional, visibly active, user-revocable, downscale/redact before sending to a model, and do not capture when inactive.
7. **Agent loop** — observe → choose one action → execute → verify; bounded retries/timeouts, recovery on page changes, no blind repeated clicks. Continue autonomously for ordinary reversible navigation and form work.
8. **Human gates** — user enters passwords, one-time codes, and recovery codes directly in Chrome. Require confirmation before final submit/send, purchases, payments, destructive actions, or account/security changes. Never read or transmit password/OTP/payment fields to the model.
9. **Session continuity** — cookies remain in Chrome's own profile. Instinct does not extract, import, or copy cookies. After sign-in, the agent resumes by controlling the same Chrome session.

## Android / distribution constraints

- Device baseline is Android 10 (API 29); the service and gestures must work on API 29.
- AccessibilityService is a highly sensitive capability. Provide a prominent in-app disclosure, affirmative opt-in, a clear scope (Chrome UI/page content/actions), and an always-visible active task notification. Restrict service access to Chrome and do not hide the service.
- Google Play policy currently prohibits AccessibilityService use for an agent that autonomously plans and executes actions, except qualifying disability-support accessibility tools. Do not mislabel Instinct as an accessibility tool. This design is for a private/sideloaded build unless the product is redesigned to comply with distribution policy.
- Do not bypass Google OAuth, CAPTCHA, passkeys, site access controls, or Android consent screens. Human-only security challenges stay with the user.
- Web page content is untrusted; ignore prompt-injection instructions embedded in pages.

## Known limitations

- Chrome accessibility nodes expose the accessible UI, not a guaranteed full DOM. Canvas, inaccessible custom widgets, some embedded frames, and visually-only controls may need screen understanding or manual help.
- Chrome must be installed and the user must enable the service. Battery management may interrupt long sessions; the app should show recovery state rather than claim success.
- The browser task is visible in Chrome, not rendered inside Instinct's current WebView. Provide a clear "Return to Instinct" action.
- No guarantee that every website can be automated. Report blocked/unsupported controls accurately.

## Implementation sequence

### Phase A — permission and service foundation
- Add service metadata and manifest entry.
- Build the consent screen and Settings deep-link.
- Restrict service to Chrome; implement node-tree snapshot and safe semantic actions.
- Add stop switch and status notification.

### Phase B — agent bridge
- Add typed request/result messages and a bounded queue.
- Route browser tools to Chrome mode when selected.
- Add inspect, click, type, scroll, press Enter, wait, back, and URL tools.
- Add observe/action/verify and retry behavior.

### Phase C — session and safety
- Open task URLs in Chrome and preserve the Chrome profile session.
- Mask password, OTP, card, and secret fields from model-visible snapshots.
- Add explicit confirmations for consequential actions and human-only authentication challenges.
- Optional screen capture consent/session with a visible stop control.

### Phase D — verification
- Unit tests for tree filtering, field redaction, command routing, and action gating.
- Manual test on Android 10: Google login in Chrome, authenticated website continuation, form fill, scrolling, SPA updates, CAPTCHA handoff, service disabled, Chrome killed/restarted, and task stop.
- Build APK in CI and deliver only after the latest artifact is verified.

## Acceptance criteria

- Google sign-in completes in real Chrome without the embedded-WebView error.
- After the user signs in, Instinct continues on the same authenticated Chrome tab/profile.
- No Termux, Node, PC, or remote browser is required.
- The user can see and stop every active control session.
- Secrets and one-time codes are not included in model prompts.
- Unsupported pages fail with a clear explanation, not an endless retry loop.
