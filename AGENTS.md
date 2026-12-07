# Project memory

When working in this repository, read [`docs/PROJECT_MEMORY.md`](docs/PROJECT_MEMORY.md) first for the durable project overview, architecture, core flows, and known boundaries. Treat it as an orientation layer, not as a substitute for current source code or feature-status documents. Verify implementation details against code and consult `docs/CHANGELOG.md` / `docs/PARITY.md` for shipped status and platform coverage.

Update the project memory when a durable architectural decision, major flow, or cross-client contract changes. Keep dated, source-linked facts; do not use this file as a task log or duplicate release notes.

## Integration and packaging ownership

The user designated one integration window and one review/test/package agent on 2026-12-07. Other modules hand off committed branches; merge those branches in this window. Run the final regression and APK build only through the designated packaging agent, on frozen source. Preserve existing module worktrees and report every failed or skipped check. Follow [docs/REVIEW_PACKAGING.md](docs/REVIEW_PACKAGING.md).

## User-approved primary navigation

The user approved the [fitness-plan V2 bottom tabs](docs/design/fitness-plan-v2.html) on 2026-12-07. Every new design draft starts from these tabs and interaction styles. Keep the order Luli → 今日摄入 → 健身计划, the centered floating rounded bar, horizontal icon and label, and the light green selected tab. Each tab opens its corresponding primary page. The design draft’s inactive 今日摄入 placeholder is a prototype limitation. Changes to the bottom tabs, including their appearance, placement, order, labels, destinations, or interactions, require explicit user authorization before implementation or inclusion in a new design draft.
