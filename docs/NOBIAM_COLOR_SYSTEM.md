# Nobiam colour system (v3, "Deepslate & Moss")

One accent (moss), one warm support (copper, tertiary). Hierarchy comes from tone, not outlines:
`background` < `surface` < `surface_variant` < `surface_raised` (popups and dialogs sit on the top step).

| Role | API | Light | Dark | Use for |
|---|---|---|---|---|
| Accent fill | `PersonalizationManager.getAccentColor()` | `#7DB85A` | `#98C97A` | launch button, selected tabs, switches, progress |
| Accent text | `getAccentTextColor()` | `#35691F` | `#B1DA97` | text and icons that sit on a surface |
| On-accent | `getOnAccentColor()` | `#0F2008` | `#11200A` | text and icons drawn on an accent fill |
| Accent container | `@color/primary_container` | `#D9EACB` | `#2A3C21` | icon chips, active nav pill, hero wash |
| Overlay accent | `@color/overlay_accent` | `#98C97A` | `#98C97A` | in-game mod menu and notifications (always dark) |

Neutrals carry a faint green undertone so they sit with the accent instead of fighting it:
light is limestone (`#EDF0EA` / `#F8FAF5` / `#E1E7DC`), dark is deepslate (`#131715` / `#1B201D` / `#252C28` / `#2E3631`).

With no user choice the accent roles follow the theme. When the user picks their own colour,
accent text is the same hue with lightness shifted until it reaches 4.5:1 on `surface`, `background`
and `surface_variant`, and on-accent is dark ink or white, whichever contrasts more. The first preset
swatch (and the previous cyan default `#28C8F4`) means "default" and keeps following the theme.

Rules:
- Never put `getAccentColor()` on text over a surface; use `getAccentTextColor()`.
- Never hard-code `Color.WHITE` on an accent fill; use `getOnAccentColor()`.
- Overlay layouts use `@color/overlay_accent`, not a hex literal.
- Cards and panels have no outline; only inputs (hairline) and the selected state (accent ring) do.
- Press feedback is `@color/ripple` (on surfaces) or `@color/ripple_on_accent` (on accent fills).

## Contrast (WCAG 2.x, computed from the palette)

| Pair | Light | Dark |
|---|---|---|
| `on_surface` on background / surface / surface variant | 13.2:1 minimum | 11.9:1 minimum |
| `text_secondary` on background / surface / variant / container | 5.05:1 minimum | 5.06:1 minimum |
| accent text on background / surface / variant / container | 5.20:1 minimum | 7.55:1 minimum |
| label on accent fill (launch button) | 7.21:1 | 8.88:1 |
| `tertiary` (copper) on surface | 5.40:1 | 7.72:1 |

Figures come from a script using the WCAG relative-luminance formula; they were not measured on a device.
