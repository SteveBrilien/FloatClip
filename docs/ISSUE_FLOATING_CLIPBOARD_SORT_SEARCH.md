# Issue: compact sort and search controls in floating clipboard

## Scope

Low-priority Android floating clipboard UI improvement.

## Requested changes

- Add a search icon to the floating clipboard panel.
- Group search and sort/filter controls in a compact narrow control group: either a short two-ended pill or four compact side-by-side icon actions, depending on fit.
- Expose sort changes directly in the floating clipboard; do not require leaving the panel.
- Align controls at the far right and avoid the overly wide sort selector in the full app.
- Reuse existing icon styling and maintain accessible touch targets.

## Acceptance

- Sort changes without leaving the floating clipboard.
- Search filters floating clipboard contents.
- Controls do not overlap trash action or message content on narrow screens.
- Verify light/dark themes and vivo T1 screen dimensions.

GitHub: issue #7.
