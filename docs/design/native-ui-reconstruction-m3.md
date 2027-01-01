# Meta 3 — Native UI reconstruction

Branch dedicated to Aria's actual UI, starting from main `5d46d8925a700d8d734ebb4e1650428cbfe63a79`. No engine, provider, persistence, downloads, playback, identity or navigation functionality is to be removed or replaced. No release APK or main merge. Reference is the documented Android 7.1 design vocabulary; original Aria branding and authorized assets remain. Existing Aria resources only; do not import private research binaries or proprietary reference artwork.

## Scope and acceptance
- Foundation: app-owned type roles, palette, spacing, group surfaces, chrome, track/list rows, controls, menus. Record measured vs design choices.
- Host: navigation, mini-player, headers, sheets, search. Validate both themes and narrow/wide phone.
- Catalog: Home, Explore, genres/subgenres, search, artist, album, singles, playlists, stations, charts, library, downloads.
- Player: full player, lyrics, queue, artwork, actions, audio controls.
- Settings and custom routes: general settings, musical experience, providers/servers, rating, long press, playlist creator, filters, other Aria-specific UI. Reimagine visual grammar rather than existing card-heavy wizard. Preserve feature semantics and action reachability.
- Validation: compile and regression tests, real Compose screenshots on fixed fixtures; matrix enumerates each route and UI state with visual feedback. Physical device acceptance separate. Temporal motion excluded from this pass.

## Batch 1 — live entry points
New reference role metrics consumed by Android host navigation and mini-player; dedicated grouped presentation of Music Experience reuses existing route, shortcut, toggle, capability and navigation callbacks. All switches in that screen retain parent-row semantics; actual rendered switch geometry is no longer delegated to M3. Navigation label 11sp and compact 30dp artwork follow documented default; existing 20dp inset retained. Dark/light render CI pending. Do not claim visual parity until captures and review.

## Batch 2 — Home, Explore, Search
- Home: compact square-card radius/caption gap (8dp/6dp design adaptation), regular supporting text, no blank subtitle and theme-aware selected track text. No changes to source composition or shelf navigation.
- Explore: preserve card aspect, responsive grid and click routes; bold label and local bottom scrim for contrast, not global duotone changes.
- Search: capture-derived 56dp art and target 76dp hit row (158–161px artwork / 212–216px pitch with estimated density). This is a visual calibration, not proven resource linkage. Preserve 48dp inner search field pending wrapper evidence; title-case tabs, selection semantics, fine row separators. Other detail track rows keep their existing 52dp art and 4dp inset. No changes to identity, source validation, playback or long-press contracts.
- Android offline fixture renders real Home, Explore and verified-catalog Search screens in light/dark. Original procedural cover fixtures only. Six screenshots, tests for row geometry and route callbacks. Contrast patch from batch 1 also retested. No physical validation yet.
