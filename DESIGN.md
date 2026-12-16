# DESIGN.md — Muse Gadget Everywhere design system

## v8 FOUNDATION (Dec 16 2026 — Westin: white borders = vibe-coded, scrap old UI)
Law: DESIGN-FOUNDATION.md + skills tv-design-system/m3-tv-design/
frontend-design-tv/google-tv-native. Core kept (wake/SDK/decoder/
pairing/commands/latency); ALL old UI/drawables scrapped.
- Color: bg #0C0E12, surface1 #181C24, surface2 #1F2530, surface3
  #262D3A, divider-fill #333C4C, text #EEF1F6 NEVER #FFF, secondary
  #C2CBD8, tertiary #8A97AD, ONE iris accent #5B6CF0/hi #7C8CFF only
  focus ring/primary/avatar ring/active tab/slider. ZERO borders:
  tonal step + shadow. Scrims flat, no live blur (2GB TCL).
- Type: display 40-48, h1 32, h2 24, body 18 floor, caption 14
  eyebrow only, medium/bold, no thin, no TV shrink below floor.
- Spacing 4/8/12/16/24/32/48; radius 8 chip/12 button/16 card/20
  modal/full pill+avatar; overscan safe 48/27dp.
- Focus: scale 1.06 + 3dp accent ring + surface step + lift 160ms;
  pressed .98; disabled .38. Focus never reorders views.
- Motion: page 220 fade+rise, corner 240/300, strip 180, thumbs 220,
  ring breathing 2.4s, reduced-motion honored.
- Components: Ui.kt library + GalleryActivity QA screen. Extend
  system first, then use. Screenshot vs foundation before release.
- Product spec unchanged from v7 (dashboard avatar main, talk in
  place voice-only, corner top-left modal, <5s measured).


## v7 (Phase 18, scrap-and-rebuild — Westin verdict Dec 15 22:01)
- tv.14 HALO reskin REJECTED (same layout). Control-panel app deleted:
  no sidebar, no Display/Media/Scenes/Device pages, no call screen.
- HOME = dashboard. Avatar main centerpiece, always visible (left
  stage, 232dp circle, state ring). Dashboard right: greeting/date,
  stat cards (Volume/Watching/Hey Muse/TV health), quick actions.
  Tabs top: Home | Settings (pairing + settings in Settings tab).
- Talk: say "Hey Muse" or ONE OK press on Talk (default focus).
  Answers in place. NO live-call click, NO second click, NO transcript.
- Hey Muse anywhere: NEVER opens app, NEVER pauses show (ducking
  focus, setWillPauseWhenDucked=false). Avatar fades in TOP-LEFT
  corner modal (150dp default), acts, thumbs-up badge + volume strip,
  fades out after acting. NO listening dot, NO listening text.
- Talk-to-act <5s budget measured: wake->surface, wake->live,
  per-command ms in voice.call status + tv.health session block.
- Lean: scenes/media/display UI ripped; command catalog kept whole.
- Session law: AssistantSession HOME/CORNER/IDLE; a call never starts
  an activity (voice.call screen=false default).

## v6 (Phase 17, HALO hybrid — Westin pick Dec 15)
- A HALO base: deep navy gradient (#070B14→#12233F, bg_halo), cyan
  #5EC8FF, scrim-glass cards (translucent fill, NO live blur on 2GB TCL).
- B grafts: row-focus system (focus 1.06 + 3dp/6px accent ring),
  single bottom volume confirmation strip over shows ("Volume 14 → 9").
- C grafts: dimmed no-bloom text (#A9BCD4), honest empty copy.
- Locks @1080p/320dpi (1dp=2px): body 30px=15sp, hero 64-76px,
  avatar 580px=290dp stage / 264px=132dp corner, state ring 8px=4dp,
  min gap 24px=12dp, safe box 1728x972, radius 18dp.
- All 9 screens: home stage, call+transcript, corner+strip, settings,
  onboarding QR, scenes, diagnostics, wake sheet, error/empty.
- tv.13 pipeline/wake law below remains in force unchanged.

## v5 (Phase 16, brand-new stage)
- The avatar IS the app: home = stage (wake chip, big avatar, state,
  live transcript, one Talk action). Rail/pages are secondary.
- Live transcript ticker under avatar on call + home; never a
  "captions unavailable" placeholder when events exist.
- Video pipeline law: latest-frame-wins, bounded queue, drop only to
  keyframe, render newest decoded output, NEVER sleep per frame.
  Source is server-capped (~448x768 ~1Mbit/s, JOIN negotiates no
  resolution); quality = hardware decode + clean references +
  native-size surface buffer, reported in diagnostics.
- Wake state always visible (chip/indicator); enable toggle in
  Settings up front; auto-restart on boot/service/call-end.

This is law for every screen in this fork. New pages are built from the
tokens and components below; one-off styling is a bug. If a screen needs
something the system does not have, extend the system here first, then
use it. Reference implementation: `Ui.kt` + `res/values/colors.xml` +
`res/drawable/*`. Screenshots for every screen live in CI artifacts
(`screenshots` workflow) and are reviewed against this file before release.

## 1. Principles

1. **10-foot first.** Readable from a couch, operable with a d-pad, no
   touch assumptions. Phones get the same world, stacked.
2. **One world.** Dark stage, blue accent, cards. Every screen looks like
   the same product; no per-screen palettes or fonts.
3. **Honest states.** Loading, empty, error, and success are designed
   states with plain-language recovery — never a blank screen, a dead
   button, or placeholder text.
4. **Focus is the cursor.** On TV the focused element must be obvious
   from across the room.
5. **Fewer steps.** Sensible defaults, skippable setup, back always
   goes back one step.

## 2. Color tokens (`res/values/colors.xml`)

| Token | Hex | Use |
| --- | --- | --- |
| `bg` | `#101014` | App background / stage |
| `surface` | `#1B1D24` | Card fill |
| `surface_hi` | `#262932` | Focused/selected fill, nav selected |
| `line` | `#2C2F3A` | Hairline borders |
| `accent` | `#6EB4FF` | Brand blue: primary actions, focus ring, links |
| `accent_ink` | `#0A1626` | Text on accent |
| `ink` | `#F2F3F5` | Primary text |
| `ink_dim` | `#9BA0AE` | Secondary text, help, labels |
| `ok` | `#4ADE80` | Ready / connected / success |
| `warn` | `#FBBF24` | Needs attention, not-yet states |
| `bad` | `#F87171` | Errors only |

Rules: never hardcode a hex in Kotlin or layouts — reference a token.
Status color is never the only signal; pair it with text ("Ready ✓",
"Not yet"). Contrast: body text `ink`/`ink_dim` on `bg`/`surface` only;
`accent` text only on `bg`/`surface`, never on `surface_hi` for body copy.

## 3. Typography

System sans (default typeface), bold for titles/buttons. Sizes in sp so
TV density and user font scale both apply.

| Role | Size | Weight | Color |
| --- | --- | --- | --- |
| Screen title (`twoToneTitle`) | 28–34sp | Bold | `ink` + `accent` word |
| Section title (`sectionTitle`) | 16sp | Bold | `ink` |
| Body / help (`bodyText`) | 15–17sp | Regular | `ink` / `ink_dim` |
| Button label | 15–16sp | Bold | `accent_ink` / `ink` |
| Status row label/value | 15sp | Regular / mono value | `ink_dim` / `ink` |
| Mono block (diagnostics) | 13.5sp | Mono | `ink` |
| Caption / footer | 12–14sp | Regular | `ink_dim` |

Minimum readable size on TV is 13sp; nothing user-facing below that.
Line spacing: body text gets +4dp leading. Titles are accessibility
headings. No all-caps button labels (`isAllCaps=false`).

## 4. Spacing grid

4dp base grid; use 4/8/12/16/20/24/32/40/48 only.

| Context | Value |
| --- | --- |
| Screen padding (wide TV) | 40dp sides, 24dp top/bottom |
| Screen padding (narrow) | 16dp sides, 8dp top/bottom |
| Content column max width | 560dp, centered |
| Card padding | 20dp sides, 16dp top/bottom |
| Card corner radius | 16dp |
| Gap between stacked actions | 8dp |
| Section title top padding | 20dp, 8dp below |
| Status row vertical padding | 5dp |
| Button min height | 42dp |
| Button horizontal padding | 16dp |

## 5. Components

### Buttons (`Ui.primaryButton` / `Ui.secondaryButton`)
- Primary: accent fill, `accent_ink` bold label — one per screen region,
  the obvious next step. Secondary: dark fill, hairline border, `ink`.
- Backgrounds are state selectors (`btn_primary_states`,
  `btn_secondary_states`) inside a ripple. Focused state: 3dp accent
  border + `surface_hi` lift. Plus focus scale 1.03 and 6dp elevation,
  animated 120ms. All three signals together; never scale alone.
- Labels are verbs in plain language ("Start setup", "Open pairing").
  Max 2 lines; if a label needs more, shorten the label.
- `Ui.actions` lays buttons in a row when they fit, stacks vertically
  when they don't or font scale > 1.2. Never clip a label.

### Cards (`Ui.card`)
`surface` fill, 1dp `line` border, 16dp radius, padding per §4. Cards
group one idea: a status, a permission, a form. Cards are not buttons
unless they contain one.

### Status rows (`Ui.statusRow`)
Optional 9dp status dot (`ok`/`warn`/`bad`), label left in `ink_dim`,
value right in mono `ink`. Live values update in place; the row never
changes height when a value changes.

### Inputs (`Ui.field`)
Secondary-button surface, 16sp `ink`, `ink_dim` hint = the label,
42dp min height, 12dp padding, focus scale 1.02. Every field has a
visible label above it wired with `labelFor`; hint alone is not a label.
Validation errors go on the field (`error=`) and focus moves to it.

### Navigation (legacy, superseded by v7)
Wide (≥840dp): left rail 156dp, icon + label rows, selected = accent
text/icon on `surface_hi`, focused = 3dp accent ring. Narrow: bottom
bar, icon over label. Focus order is rail → content, top → bottom.
Page switches preserve field values and scroll to top.

### Progress (wizard)
"Step N of M" caption + horizontal bar, accent on `line`. Back is a
secondary button and hardware BACK; skip is offered on every optional
step; primary is always the last, focused action, scrolled into view.

### Call screen
Avatar card 420dp square centered (placeholder text until video),
status line with live region, level meter 420×10dp, actions
Start / Mute / End. Mic state is always visible in words. Captions
absence is stated, not faked.

## 6. Focus & d-pad rules

- Every focusable shows the accent ring; test by traversing the whole
  screen with only d-pad + OK + BACK.
- Initial focus: the primary action (wizard, call) or current nav item
  (control). Never nothing-focused on open.
- Focus must scroll into view (`requestRectangleOnScreen`) after
  programmatic focus changes.
- BACK: wizard → previous step; call → end call then leave; elsewhere
  → default. BACK never silently discards typed input.
- No focus traps: from any element, d-pad can reach every other element
  or BACK exits the region.

## 7. Motion

120ms focus scale/elevation only. No entrance animations, no parallax,
nothing that delays input. Respect disabled-animations in tests.

## 8. Iconography

Vector drawables in `res/drawable/ic_*.xml`, 22dp in nav, tinted with
the label color (`accent` selected, `ink_dim` otherwise). One icon per
destination, reused everywhere that destination appears. No emoji as
UI icons; status dots and ✓ in text are the only glyphs.

## 9. States & copy

- Loading: say what is happening ("Connecting…", "Working…") and disable
  the triggering buttons; re-enable on completion, success or failure.
- Empty: name the empty thing and the next action ("No saved scenes
  yet. Add a message and scene ID above, then save your first scene.").
- Error: plain language + recovery ("Microphone test failed: …",
  "Grant microphone permission above, then test again."). Raw exception
  text only in details/diagnostics, never as the headline.
- Success: confirm in place (checkmark, status text), don't navigate
  away without telling the user.
- Copy is short, concrete, no jargon, no placeholder/lorem text ever.
  Every string lives in `strings.xml`.

## 10. Do / Don't

Do: `Ui.primaryButton(this, getString(R.string.setup_start))`, tokens,
8dp gaps, status row with dot + words, skip on optional steps.
Don't: hardcoded hex/dp off-grid, a second primary button competing in
the same card, text below 13sp, color-only status, a button that does
nothing, a screen that requires touch, BACK that exits a wizard.

## 11. Contrast, truncation, disabled, overscan

Measured contrast (WCAG): `ink` on `bg` 17.1:1, `ink` on `surface`
15.2:1, `ink_dim` on `bg` 7.3:1, `ink_dim` on `surface` 6.4:1,
`accent` on `bg` 8.7:1, `accent_ink` on `accent` 8.3:1. Gate: body
text pairs ≥ 4.5:1, large text/UI ≥ 3:1; a new token pair must be
measured and added here before use.

Truncation: screen/section titles and status values are single-line,
ellipsize=end; help/body wraps fully (scroll beats truncation on TV);
button labels max 2 lines, never ellipsize mid-verb — shorten the label.

Disabled: 38% opacity, no accent ring, no scale, no ripple; d-pad
traversal skips disabled controls. Pressed: `surface_hi` fill + 1dp
accent border (nav) / ripple (buttons).

Overscan: wide-TV screens keep ≥40dp side padding and consume window
insets (`fitsSystemWindows`); critical content and focus rings never
sit in the outer 5% of the panel. Verify at 1080p; 4K scales by density.

## 12. QA gate

Before release: lint clean, Python unit tests green, `screenshots`
workflow artifact reviewed screen-by-screen against this file (padding,
alignment, truncation, focus ring, contrast), crash-path audit
(rotation/resize, service restart, reboot, network loss, token missing).
Fix, re-screenshot, keep before/after in the QA folder.


## Focus radius rule (Phase 7)

Button radius token is 14dp, card 16dp, nav 12dp. For every focusable
component the background selector, ripple mask, and view outline MUST
use the same token (`Ui.roundedClip`), `stateListAnimator` is null
(the default animator shadows with a square outline), and every
ancestor container sets `clipChildren=false` + `clipToPadding=false`
(`Ui.noClip`) so the 1.03 focus scale is never clipped flat. QA
screenshots must show focused and unfocused states of primary,
secondary, nav, and field components.

## Focus never reorders views (Phase 8 — hard rule)

A focus-change handler must NEVER call `bringToFront()`, remove/re-add,
or rebuild children. In a LinearLayout `bringToFront()` moves the child
to the end: on a real TCL TV dpad-up swapped Media/Scenes in place and
stranded Home/Display/Device (Dec 14 field bug). Z-lift is
`translationZ` only. Nav order is static Home/Display/Media/Scenes/
Device with explicit `nextFocusUp/Down` (wide) or `Left/Right`
(narrow) chains; horizontal button rows (`Ui.actions`) get explicit
`nextFocusLeft/Right` chains. QA gate includes
`FocusTraversalTest`: dpad-walks every nav item both directions,
asserts child order unchanged after every press, and asserts sibling
buttons never overlap or touch (≥4dp gap). Screenshots verified at
1920×1080 across 213/240/320dpi; emulator density alone is not proof
— panel density differs and oversized tokens touch on a 55-inch TV.
TV tokens (Phase 8 downscale): button 42dp min height / 13.5sp, card
padding 16×12dp, content column 560dp, rail 156dp, row gap 12dp,
titles ×0.82 and body ×0.85 on wide screens.

## v2 voice-first (Phase 10, Westin Dec 14)
Home is live voice mode, not a control panel: circular avatar +
listening state + Talk + example commands; rail secondary; no
chat/typing UI. Avatar is circular-masked (oval outline clip), no
rectangular box, state ring: accent=listening/thinking, green=
speaking (level), dim=idle/muted. Corner PiP is the same circular
avatar, 168dp, tap returns to call. Wake listening shows a visible
indicator overlay whenever the mic is on; detector status is honest
(VAD trigger until SDK native model bundles). Volume changes fade.
QA: TCL panel profile (1080p, panel density), overlap/touching +
focus-traversal automated checks, every screen screenshot-reviewed;
emulator-only QA is not proof.

## v3 persistent avatar (Phase 12, Westin Dec 15)

Field verdict tv.7: spacing/text/buttons pristine. Avatar rules now law:

1. **Talk-ready on open.** Home is the avatar chilling like the Muse iOS
   app; service auto-starts when paired; just talk (Hey Muse) or pick
   Live call / Voice message. No start-service/start-call click-through.
2. **Persistent presence.** HOME (full, in-app) -> CORNER (over other
   apps while talking) -> HIDDEN (idle fade) -> wake brings him back.
   Corner (TL/TR/BL/BR) and size (96-260dp) are settings
   (`avatar_corner`, `avatar_corner_size_dp`); overscan-safe 28dp margin;
   overlay is non-focusable, never steals dpad, never overlaps controls
   as an empty hollow circle: PiP only appears with live frames flowing
   and fades in/out (300ms).
3. **Crop, never stretch.** Portrait source into circle = center-crop
   transform (`AvatarCrop`, head/shoulders focus 35%), aspect preserved
   exactly. A stretched face is a release-blocking bug, unit-tested.
4. **A/V sync.** Audio jitter lag is measured (`audio_pipeline_ms`);
   video release is delayed by the difference (`AvSync`, clamped
   240ms); perceived offset reported in call status, target <80ms.

## v4 consolidation (Round 1, Dec 15)
One token source in `Ui.kt`: spacing 4/8/12/16/24/40, button 44dp/14sp,
caption floor 13sp (nothing user-facing below), section 15sp, row gap
12dp, focus scale 1.04/140ms decelerate, page enter fade+10dp rise
180ms. Reduced-motion (animator scale 0) = instant states. Shared
components: `chip` (dot+label pill), `stateCard` (empty/loading/error
with recovery action), `choiceRow` (label · value ›), `focusLift`
(translationZ only), `enter`. No raw-px padding, no per-screen sizes.
