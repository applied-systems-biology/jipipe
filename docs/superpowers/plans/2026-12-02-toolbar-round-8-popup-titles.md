# Toolbar UX Round 8 (Popup Titles) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every popup opened from a toolbar dropdown button carries a title header in the overflow menu's section-header style: group menus titled by the group label, button menus titled by the action's label.

**Architecture:** One change inside the toolbar package. `fillCollapsedMenu` prepends the existing drawer section header; a show-time injection in `JIPipeDesktopToolBarAction` titles caller-owned button popups without touching any caller.

**Tech Stack:** Java 21, Swing, Maven multi-module, JUnit 5 (jipipe-core).

**Spec:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`, section "UX rulings round 8 (2026-12-02, popup titles; binding)". The plan argues from that section; executors read both.

## Global Constraints

- Java 21; offline Maven only: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q ...` (the "No Duplicate Classes Allowed!" enforcer output about ACP package-info classes is pre-existing and non-fatal)
- No em or en dashes anywhere (code, comments, Javadoc, strings); plain hyphens only
- No caller changes: every host that builds popup menus keeps its code untouched; the injection lives in the toolbar layer
- The header is a non-selectable bold JLabel in the drawer's exact style (Font.BOLD, empty border 6/12/2/12, LEFT_ALIGNMENT)
- No Swing structure tests; peer-free contracts only
- Commit subjects carry `(#1400)`

## Review Focus

1. **The show-time injection must be idempotent and refill-safe:** a popup whose host refills its content on `popupMenuWillBecomeVisible` (e.g. the ROI manager's edit menu) must end up with exactly one header, after the refill; a static popup must never accumulate headers across shows.
2. **The drawer and collapsed popups stay correct:** the drawer keeps its per-group headers (no double headers when a group popup is shown from the drawer), the collapsed popup gains exactly one header, and the "No items" case still works.
3. **No caller-visible behavior change:** popup identity is preserved (the caller's JPopupMenu object is still the one shown), popup listeners of hosts still run, and non-toolbar popups (UIUtils.addPopupMenuToButton used outside the toolbar) are unaffected.

---

### Task 1: Popup titles (group menus + button menus)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenus.java` (fillCollapsedMenu prepends the section header; expose a header factory usable by the action path, e.g. an overload taking the title string)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java` (setPopupMenu registers a show-time listener that inserts the header - the action's label - as the first component, guarded by a marker so re-insertion is idempotent; the listener is added once per popup)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenusTest.java` (extend: collapsed popup has the group label header first; button-popup injection inserts the label header, is idempotent, and survives a simulated refill; drawer behavior unchanged)

**Interfaces:**
- Produces: `fillCollapsedMenu` popups start with the group label header; every `JIPipeDesktopToolBarAction`-attached popup starts with the action's label header when shown. No public API changes beyond what the injection needs internally.

**Presentation rules (binding):**

1. Group menus: `fillCollapsedMenu` inserts `createSectionHeader(group)` before the rows (including the "No items" fallback case: header first, then the disabled item).
2. Button menus: the injection runs at `popupMenuWillBecomeVisible`; if the popup's first component is not the header for this action, insert it at index 0. The header text is the action's label (the `label` field carried for menu-mode surfaces). The guard marker must distinguish "the header of THIS popup" from any first component (e.g. a client property or the JLabel reference).
3. The header is never added to nested submenus (JMenu instances inside the popup keep their own titles) and never to the drawer (which builds its own headers per group).

- [ ] **Step 1: Write the peer-free tests first** (header first in collapsed popup; injection idempotent + refill-safe; assert the drawer fill is unchanged) - verify RED.
- [ ] **Step 2: Implement** the two seams.
- [ ] **Step 3: Run the focused tests to GREEN**: `mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`. All pre-existing tests pass unmodified.
- [ ] **Step 4: Commit** `feat(#1400): popup titles for toolbar dropdown menus`

### Task 2: Verification and close-out

**Files:** none (verification only). The controller handles the push and the work-item handoff note.

- [ ] **Step 1: Full core suite**: `mvn -q -pl jipipe-core -o test` -> 0 failures (baseline 2367 run / 2 pre-existing skips; round 8 adds popup-title tests). Full reactor: `mvn -q -o compile -DskipTests` (timeout 600000 ms, never abort mid-run).
- [ ] **Step 2: Xvfb screenshot pass** of a dropdown popup with its title (reuse the /tmp island harness pattern if it can open a popup; if not feasible headlessly, state so and rely on the peer-free tests plus the human eye pass).
- [ ] **Step 3: Report** (no commit): suite numbers, compile result, screenshot findings; the controller pushes and posts the handoff note.
