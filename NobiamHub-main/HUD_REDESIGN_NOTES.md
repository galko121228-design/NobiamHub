# Nobiam Hub — Field Deck in-game HUD

## Design direction

The in-game interface has been redesigned as a compact **Field Deck** control surface. It is a new visual direction, not a restyle of the previous screenshot layout: a narrow vertical dock, a session header, fast filters, a dedicated quick-action strip, and a responsive module library (one to four columns depending on the available landscape width).

Palette: deep forest graphite, Nobiam moss green as the primary action color, and amber as a secondary highlight. The panel is translucent so the Minecraft world remains faintly visible behind it. The default menu opacity is 88%; existing user-selected opacity values remain respected.

## In-game usability

- Navigation uses a compact dock with larger touch targets and short labels.
- Module cards have a stronger visual hierarchy: icon, name, short description, favorite, state, and configuration entry.
- The module library adapts from one to four columns to preserve label width and touch comfort across different landscape screen sizes.
- Search and category filters remain available without leaving the module library.
- The enabled-module counter and favorite bulk action are available in the quick-action strip.
- The destructive "Disable all" action asks for confirmation.
- The HUD Editor toolbar is a detached compact panel; leaving the editor restores the menu scrim.
- Floating mod buttons, external keycaps, HUD Editor selection states, notifications, cursor and FPS/CPS panels share the new cyan / midnight identity.

## Behavior preservation

Existing module providers, toggle handlers, favorite persistence, module configuration renderers, external button overrides, and overlay positioning callbacks remain the source of truth. The layout changes retain the IDs consumed by the existing overlay controller and adapter.

## Checks

- Parsed all Android resource XML files successfully.
- Checked resource references in the updated overlay layouts.
- Checked that Java view IDs used by `ModMenuOverlay` and `ModMenuAdapter` are present in the layouts.
- Full Android resource processing / APK build was not available in this environment: the Gradle wrapper needs Gradle 8.13 from `services.gradle.org`, but network access was unavailable. Runtime validation on a device is still required.

Build from the project root with:

```bash
./gradlew :app:assembleDebug
```

## Nobiam Moss update

- Overlay palette moved from cyan/midnight to the launcher's green identity (#8CC866 accent, amber for favorites); surfaces are ~80-85% opaque so the world shows through.
- Menu opacity slider now goes 45-100% (default 90%).
- Enabled modules: solid green status pill + green accent bar on the card.
- New: session timer in the dock, compact side panel mode (game stays visible), haptic feedback toggle.
