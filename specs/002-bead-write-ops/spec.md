# Feature Specification: Bead Write Operations

**Feature Branch**: `002-bead-write-ops`
**Created**: 2026-08-15
**Status**: Shipped
**Input**: User description: "Now we want to add some 'write' capabilities. 1. Edit a title from list or from detail. Add a pencil icon to enable this mode. 2. Similarly edit capability for most/all fields in Detail page, including Description and Notes (multiline text boxes, mono-spaced font). Some editors should be drop-downs, like, e.g., type. Use your judgement, things like the dates should not be editable. 3. A close-bead button next to the status edit (as a quick edit). 4. A 'x' to delete a label in the detail view (with confirmation) 5. A 'create bead' button. I think we can put it in top nav, left of 'Workspace'. Title, description, priority, type, etc."

## Overview

Feature 001 delivered a read-only viewer: a filtered, sorted issue list with a detail
panel. Every change to an issue still requires leaving Monocle for a terminal. This
feature turns the viewer into an editor for the fields a person actually changes while
triaging — title, status, type, priority, assignee, estimate, labels, and the four
long-form text fields — plus the two whole-issue actions that bracket triage: closing an
issue and creating one.

The tracker remains the sole owner of the data. Every change here is a write to Beads,
immediately readable from the tracker's own command line or another Monocle window,
and every saved value the user sees afterward is re-read from the tracker rather than
assumed.

## Clarifications

### Session 2026-08-15

- Q: Where do transient notices (close confirmation, created-but-filtered-out) live? → A: A full-width notice box in the page shell directly below the top navigation, outside every morph target; server-rendered, one message at a time, cleared by the next round-trip, no auto-dismiss.
- Q: What happens when a field changed in the tracker while an editor for it was open? → A: Detect on every field — compare the tracker's current value against what the editor was seeded with, refuse the write on a mismatch, and show both values so the user chooses.
- Q: When is a suggestion-list read too expensive to attempt? → A: No threshold — always attempt it on editor open. The read costs what the list already spends on every render, and it happens on an explicit user action; FR-016c covers genuine failures only.
- Q: Is the list's pencil affordance always visible or revealed? → A: Revealed on row hover OR keyboard focus in the list — never hover alone — and permanently visible in the detail panel.
- Q: What happens when multi-line text is pasted into a single-line editor? → A: Collapse newlines and whitespace runs to single spaces in the editor, visibly, and let the user commit the result — never normalize silently at write time.
- Q: Do open-set suggestions come from the full issue set or the current view? → A: The full set, every status including closed. A recency window (e.g. 90 days) is an allowed bound on the read, but it MUST be a stated tuning lever, not a silent narrowing.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Fix a title without leaving the page (Priority: P1)

While scanning the issue list, the user spots a title with a typo or an unclear phrase.
A pencil affordance on the title — in the list row and in the detail panel — turns that
title into an editable field in place. The user corrects it, commits, and the corrected
title is shown, read back from the tracker. Nothing else on the page moves: the list
does not reload, the scroll position does not jump, filters and sort are untouched, and
any open detail panel stays open on the same issue.

**Why this priority**: It is the smallest change that is genuinely useful on its own,
and it exercises the entire write path end to end — affordance, in-place editor, commit,
tracker write, error surface, re-read. Every later story reuses that path. Shipping only
this story leaves a viewer that can also fix its most-frequently-wrong field.

**Independent Test**: Open the list, click the pencil on any row's title, type a new
title, commit, then confirm from outside Monocle — the tracker's own command line —
that the tracker holds the new title, and that a page reload shows it too.

**Acceptance Scenarios**:

1. **Given** the issue list is displayed, **When** the user activates the pencil on a
   row's title, **Then** that title becomes an editable text field seeded with the
   current title, focused, with commit and cancel affordances, and every other row stays
   read-only.
2. **Given** a title editor is open with a changed value, **When** the user commits,
   **Then** the change is written to the tracker and the row shows the value read back
   from the tracker, with no full-list reload and no change to scroll, filter, sort, or
   page position.
3. **Given** a title editor is open with a changed value, **When** the user cancels,
   **Then** the editor closes, the original title is shown, and nothing is written.
4. **Given** a title editor is open, **When** the user clears the field and commits,
   **Then** the change is rejected with a visible message, the entered value is
   preserved in the still-open editor, and nothing is written.
5. **Given** the detail panel is open on an issue, **When** the user edits and commits
   the title there, **Then** the panel shows the new title, and the corresponding list
   row shows the new title as well without the list being re-fetched from scratch.
6. **Given** a title editor is open, **When** the tracker rejects the write (issue
   deleted elsewhere, tracker unavailable, workspace unreachable), **Then** a message
   naming the failure is shown next to the editor, the editor stays open with the user's
   text intact, and no other part of the page changes.
7. **Given** a title editor is open and the issue's title was changed elsewhere since the
   editor opened, **When** the user commits, **Then** the write is refused, both the
   tracker's current title and the user's text are shown, and the user can either commit
   over it or take the tracker's title and abandon the edit.
8. **Given** the user is navigating the list by keyboard, **When** a row takes focus,
   **Then** its pencil is revealed and can be activated without a pointer, and the row's
   layout does not shift as it appears.

---

### User Story 2 - Edit the rest of an issue from the detail panel (Priority: P2)

Triage is more than titles. From the detail panel the user changes status, type,
priority, assignee, and estimate through editors matched to each field — a closed set of
values is a dropdown, an open set like assignee is a dropdown of what is already in use
that also accepts a new value, free text is a text field — and rewrites the long-form
fields (description, design, acceptance criteria, notes) in multi-line editors that show
the text in a monospaced face at a size that makes prose, lists, and code fragments
legible and preserves the line structure the author typed. Fields the tracker computes
or stamps — identifiers, all dates, counts, creator, close reason — are shown but never
editable.

**Why this priority**: This is the bulk of the value, but it depends on the write path
proven by US1 and it is where field-specific judgment lives (which editor, which values,
which fields are off limits). It is worth doing second and worth doing carefully.

**Independent Test**: Open an issue in the detail panel, change one field of each editor
kind (closed-set dropdown, open-set assignee, short text, number, long-form text),
commit each, and confirm from outside Monocle that exactly those fields changed and no
others.

**Acceptance Scenarios**:

1. **Given** the detail panel is open, **When** the user opens the editor for a field
   whose values are a closed set (status, type, priority), **Then** the editor offers
   exactly the values the tracker accepts for that field, with the issue's current value
   preselected — with the single exception that the status editor omits closed, which is
   reached only through the close control (FR-027).
2. **Given** a closed-set editor is open, **When** the user picks a different value,
   **Then** the change is written immediately without a separate confirm step, and the
   field shows the value read back from the tracker.
3. **Given** the detail panel is open, **When** the user opens a long-form field's
   editor, **Then** the field becomes a multi-line editor in a monospaced face, seeded
   with the stored text including its line breaks, sized to show a useful amount of it
   at once and growable or scrollable for longer text.
4. **Given** a long-form editor is open, **When** the user types a newline, **Then** a
   newline is inserted rather than the edit being committed — long-form editors commit
   only through their explicit commit affordance.
5. **Given** any editor is open with unsaved changes, **When** the user moves focus
   elsewhere on the page, **Then** the editor stays open with the user's text intact and
   nothing is written — commits are always explicit.
6. **Given** the user has committed a change to one field, **When** the panel is
   re-rendered, **Then** only that field differs in the tracker; fields another person
   or agent changed in the meantime show their new values rather than being reverted.
7. **Given** an issue is displayed, **When** the user inspects a computed or stamped
   field (id, created/updated/started/closed dates, comment and dependency counts,
   creator, close reason), **Then** no edit affordance is offered for it.
8. **Given** an editor is open for a field, **When** the entered value is not acceptable
   for that field (a blank title, a non-numeric estimate), **Then** the write is
   rejected with a visible message naming the problem, the editor stays open with the
   entered value, and nothing is written.
9. **Given** any field editor is open — a text field, a long-form editor, or a
   closed-set chooser — and that field was changed in the tracker since the editor
   opened, **When** the user commits, **Then** the write is refused, both values are
   shown, and nothing is written until the user chooses which one survives.

---

### User Story 3 - Close an issue, on the record (Priority: P3)

Closing is the most common single status transition, and the one worth a sentence of
explanation — the tracker keeps a close reason, and six months later it is the only
thing that says why the work stopped. A close control sits beside the status field in
the detail panel. Activating it opens a prompt for that reason; submitting it closes the
issue and **ends the session with it**: the panel is dismissed and the list is
refreshed. If the list's active filters exclude closed issues — the common case — the
row is simply gone. Because both surfaces that could have shown the result may now be
absent, the system says what it did, naming the issue. An already-closed issue offers no
close control.

The prompt is the confirmation. There is no second "are you sure?", because typing why
you are closing something is a better confirmation than clicking a button that asks
nothing.

**Closed is deliberately absent from the status dropdown.** It is the one value that
editor does not offer, so that closing always goes through the control that asks for a
reason. This is not only about awkwardness — a status-editor close cannot carry a
reason at all, and would silently produce closed issues with nothing recorded against
them. Reopening still runs through the dropdown, which offers every non-closed value:
an issue enters the closed state through the control that asks why, and leaves it
through the ordinary field editor.

Closing is the one write in this feature that re-fetches the list. Every other commit
updates a value in place precisely so the list cannot move under the user; closing is
different because the issue may no longer belong in the view at all, and leaving a
closed issue sitting in an "open issues" list would be a lie about what the tracker
holds.

**Why this priority**: High-frequency, self-contained, and dependent on the status
editor from US2 — it sits beside it and constrains what that editor may offer, so it
ships after it.

**Independent Test**: Open an open issue in the detail panel while the list is filtered
to open issues, activate the close control, type a reason, submit, and confirm that the
panel is gone, the row is gone, and — from outside Monocle — that the status is closed,
the close timestamp is set, and the close reason holds what was typed.

**Acceptance Scenarios**:

1. **Given** the detail panel is open on an issue that is not closed, **When** the user
   activates the close control, **Then** a prompt for the close reason is presented and
   nothing is written until it is submitted.
2. **Given** the close-reason prompt is open with a reason typed, **When** the user
   submits it, **Then** the issue is closed in the tracker and the typed text is stored
   as its close reason.
3. **Given** the close-reason prompt is open, **When** the user cancels or dismisses it,
   **Then** nothing is written, the issue stays open, and the panel is unchanged.
4. **Given** the close-reason prompt is open with a blank or whitespace-only reason,
   **When** the user tries to submit, **Then** the submission is refused with a message
   and the issue stays open.
5. **Given** the status editor is open on any issue, **When** its values are listed,
   **Then** closed is not among them, and every non-closed value the tracker accepts is.
6. **Given** the close succeeded, **When** the response is applied, **Then** the detail
   panel is dismissed, the list returns to its full width, and the address no longer
   names the closed issue.
7. **Given** the close succeeded and the list's active filters exclude closed issues,
   **When** the list refreshes, **Then** the closed issue's row is absent and the
   result count and paging reflect its absence.
8. **Given** the close succeeded and the list's active filters include closed issues
   (or no status filter is applied), **When** the list refreshes, **Then** the row
   remains and shows the closed status.
9. **Given** the close succeeded, **When** the panel and possibly the row disappear,
   **Then** the system states that the issue was closed and names it, so the
   disappearance is explained rather than inferred.
10. **Given** the list refreshes after a close, **When** it re-renders, **Then** the
    filters, sort, and page in effect before the close are still in effect after it.
11. **Given** the detail panel is open on an already-closed issue, **When** the panel
    renders, **Then** no close control is offered and the stored close reason is shown.
12. **Given** the panel holds editors with unsaved text, **When** the user activates the
    close control, **Then** the user is warned before the panel is dismissed and the
    text discarded.
13. **Given** the close write fails, **When** the failure is reported, **Then** the
    prompt stays open with the typed reason intact stating what failed, the panel is not
    dismissed, the list is not refreshed, and the issue's displayed status still
    reflects the tracker.
14. **Given** the standalone full-page view of an issue (no list, no dismissible panel),
    **When** the user closes the issue there, **Then** the same prompt is presented and
    the page re-renders in place showing the closed status, the reason, and the
    tracker-stamped close date.
15. **Given** an issue was closed, **When** the user opens it again and picks a
    non-closed status from the status editor, **Then** the issue is reopened and the
    close control is offered again. The previous close reason is **not** shown, because
    the tracker discards it on reopen (FR-030a) — and nothing invents one in its place.

---

### User Story 4 - Create an issue without leaving the list (Priority: P4)

A create control in the top navigation, immediately left of the workspace selector,
opens a form for a new issue in the currently active workspace: title (required), type,
priority, description, assignee (drop-down of current values or type something new),
and labels. On success the form closes, the new issue is opened in the detail panel,
and the list reflects it. On failure the form stays open with everything the user typed
and states what went wrong.

**Why this priority**: Independently valuable and independent of the editing stories,
but a user who cannot create from Monocle can still create from the terminal, and this
duplicates a path that already exists.

**Independent Test**: Activate the create control, fill in a title and a type, submit,
and confirm from outside Monocle that an issue with that title exists in the active
workspace.

**Acceptance Scenarios**:

1. **Given** any page with a reachable active workspace, **When** the user activates the
   create control, **Then** a form opens offering title, type, priority, description,
   assignee, and labels, with the tracker's defaults preselected for type and priority.
2. **Given** the create form is open with a title entered, **When** the user submits,
   **Then** the issue is created in the **active** workspace, the form closes, the new
   issue is shown in the detail panel, and the list reflects the new issue subject to
   the filters currently applied.
3. **Given** the create form is open with a blank or whitespace-only title, **When** the
   user submits, **Then** the submission is rejected with a visible message, the form
   stays open with the entered values, and nothing is created.
4. **Given** the create form is open, **When** the user cancels, **Then** the form
   closes and nothing is created.
5. **Given** the create submission fails in the tracker, **When** the failure is
   reported, **Then** the form stays open with every entered value intact and states
   what failed.
6. **Given** the newly created issue does not match the currently applied filters,
   **When** the create succeeds, **Then** the user is still shown the new issue in the
   detail panel and is told it is not in the current list view rather than being left to
   wonder where it went.

---

### User Story 5 - Add and remove labels (Priority: P5)

Labels shown in the detail panel each carry a remove affordance. Activating it asks for
confirmation naming the label; confirming removes that one label from the issue and the
label display re-renders without it. Declining changes nothing.

Alongside them is an add affordance offering the labels already in use in the workspace
as choices while accepting a label that does not exist yet — the same open-set shape as
the assignee editor (FR-016a), for the same reason: a label vocabulary grows, and a UI
that can only reuse existing labels cannot start a new one. Adding takes no
confirmation; it is undone by the remove affordance sitting next to the result.

**Why this priority**: The narrowest slice of value here, and it holds the feature's
only destructive action, so it is worth shipping last with its confirmation step
intact.

**Independent Test**: Open an issue with two or more labels, add a label that is new to
the workspace, then remove a different one and confirm. Verify from outside Monocle that
the added label is present, the removed one is gone, and the rest are untouched.

**Acceptance Scenarios**:

1. **Given** the detail panel shows an issue with labels, **When** the user activates a
   label's remove affordance, **Then** a confirmation naming that specific label is
   presented and nothing is written until it is confirmed.
2. **Given** the confirmation is presented, **When** the user confirms, **Then** that
   label alone is removed from the issue in the tracker and the panel's labels re-render
   from the tracker's response.
3. **Given** the confirmation is presented, **When** the user declines or dismisses it,
   **Then** nothing is written and the labels are unchanged.
4. **Given** the issue's last remaining label is removed, **When** the panel re-renders,
   **Then** the label area is absent or empty rather than showing an empty artifact.
5. **Given** the label was already removed by someone else, **When** the user confirms
   removal, **Then** the result is reported as a success or a clear message and the
   panel shows the tracker's current labels — the user is never shown a label the
   tracker no longer holds.
6. **Given** the detail panel is open, **When** the user activates the add-label
   affordance, **Then** an editor opens offering the labels already in use in the active
   workspace, with a label that is not among them still enterable.
7. **Given** the add-label editor holds a label, **When** the user commits it, **Then**
   that label alone is added to the issue, the issue's existing labels are unchanged,
   and the label display re-renders from the tracker's current labels.
8. **Given** an issue that already carries a label, **When** the user adds that same
   label again, **Then** the issue still carries it exactly once and the attempt is not
   reported as an error.
9. **Given** the add-label editor is open, **When** the user commits a blank or
   whitespace-only value, **Then** it is rejected with a message and nothing is written.
10. **Given** an issue with no labels at all, **When** the panel renders, **Then** the
    add affordance is still offered — an unlabelled issue must be labellable.

---

### Edge Cases

- **Concurrent external change, different field**: someone edits the same issue from the
  CLI while an editor is open here. The commit writes only the field the user edited, so
  the other change survives; the re-render shows both. The user's in-progress text is
  never silently overwritten by a background refresh.
- **Concurrent external change, same field**: the field the user is editing was changed
  underneath them. The commit is refused (FR-002a), both values are shown, and the user
  decides which survives — nobody's work disappears without someone choosing.
- **Issue deleted or renamed externally before commit**: the write fails, the failure is
  named in place, and the user's text is preserved so it can be copied elsewhere.
- **Workspace becomes unreachable** (unplugged drive, deleted directory) while a page is
  open: write affordances are not offered on a render of an unreachable workspace, and a
  commit attempted against one fails with a message naming the workspace rather than
  appearing to succeed.
- **Tracker unavailable or failing** (not installed, refusing the command, unreadable
  output): a visible error state, never a silently discarded edit and never an empty
  view.
- **Several editors open at once**: each commits independently; committing one does not
  discard the others' unsaved text.
- **Closing while editors hold unsaved text**: the close dismisses the panel, so the
  user is warned first (FR-008) and can commit or abandon deliberately.
- **Abandoning the close-reason prompt**: cancelling, dismissing, or navigating away
  from the prompt leaves the issue open and untouched — the reason is not a pending edit
  that gets saved later.
- **An issue closed elsewhere while the reason prompt is open**: the write is reported
  honestly rather than presented as this user's close, and the panel re-renders from the
  tracker.
- **Closing the issue that is not the list's only visible row** — e.g. closing the last
  matching issue on the last page: the refreshed list shows an honest empty or shorter
  page rather than a page number with nothing on it.
- **Unsaved edits when navigating away** (row click, dismiss, browser back, workspace
  switch): the user is warned before losing unsaved text.
- **A committed value changes the row's place under the current sort or filter** (a
  title edit under a title sort, a status change to a non-closed value under a status
  filter): the row is updated in place and does not jump or vanish mid-interaction; the
  ordering the tracker would now produce appears on the next list fetch. **Closing is
  the deliberate exception** (FR-025) — it refreshes the list immediately, because a
  closed issue left sitting in an "open issues" list misrepresents the tracker.
- **Very long text** in a long-form field: the editor stays usable (scrolls rather than
  growing without bound) and the whole value is written, not a truncated one.
- **Editing the title of a row whose issue is not the one open in the detail panel**:
  both surfaces end up showing the tracker's value for the issue that was edited, and
  the panel's issue is not disturbed.
- **Values that look like markup or shell syntax** in any edited text: stored verbatim,
  rendered as text, never as markup or as anything the shell interprets.
- **Text containing newlines pasted into a single-line editor** (a sentence wrapped by a
  terminal, a paragraph from an editor): the newlines and whitespace runs collapse to
  single spaces in the editor, in front of the user, who then commits the visible result
  or fixes it first (FR-016g). No words are dropped and nothing is normalized behind the
  user's back.
- **Closing an issue whose tracker rules forbid it** (unsatisfied gates, pinned): the
  refusal from the tracker is shown to the user rather than being retried with force.

## Requirements *(mandatory)*

### Functional Requirements

**Write path (all stories)**

- **FR-001**: The system MUST perform every issue change as a write to Beads. No issue
  data may be stored, queued, or cached anywhere else, and no change may be reported as
  saved before the tracker has accepted it.
- **FR-002**: A commit MUST send only the fields the user changed. A write MUST NOT
  rewrite fields the user did not edit, so concurrent changes to other fields survive.
- **FR-002a**: Before writing a field, the system MUST compare that field's current value
  in the tracker against the value the editor was seeded with. If they differ, the write
  MUST be refused: the system MUST show both the value now in the tracker and the value
  the user entered, MUST keep the user's text, and MUST offer both ways out — commit over
  the tracker's value, or adopt the tracker's value and abandon the edit. This applies to
  every value-replacing commit, a closed-set chooser included. Adding and removing labels
  are set operations rather than value replacements and are exempt, keeping the
  idempotent semantics of FR-043.
- **FR-002b**: FR-002a narrows the conflict window; it does not close it. The tracker
  offers no compare-and-set, so a change landing between the comparison and the write
  still wins by arriving last. The system MUST NOT present the check as a guarantee, and
  MUST NOT automatically retry a refused write.
- **FR-003**: After a successful write, the affected surface MUST re-render from a fresh
  read of the tracker. The user MUST NOT be shown a locally assumed value.
- **FR-004**: A failed write MUST produce a visible message that names what failed,
  MUST leave the user's entered value in place and editable, and MUST NOT change the
  displayed value of the field.
- **FR-005**: Commits MUST be explicit. Moving focus away from an open editor MUST NOT
  commit it and MUST NOT discard it. The one exception is a closed-set editor
  (FR-013), where choosing a value IS the explicit act.
- **FR-006**: Every editor that holds an uncommitted value MUST offer a cancel that
  restores the stored value and writes nothing. A closed-set chooser has none to hold
  (FR-005), so its "cancel" is choosing the original value again.
- **FR-007**: Write affordances MUST NOT be offered when the active workspace is
  unreachable or its issue data could not be read.
- **FR-008**: The system MUST warn the user before an in-page navigation or a page
  unload discards unsaved editor text.
- **FR-009**: All user-entered text MUST be stored verbatim and rendered as text —
  never as markup, and never in a way that lets it be interpreted as a command by the
  tracker invocation.
- **FR-009a**: Notices that report the outcome of a write MUST render in a single notice
  region in the page shell, spanning the shell's full width directly below the top
  navigation. That region MUST live **outside every morph target**, so a notice survives
  the fragment updates that produced it — including the list refresh and panel dismissal
  of a close (FR-024, FR-025). It MUST hold one message at a time, MUST be replaced or
  cleared by the next server round-trip, and MUST NOT disappear on a timer.

**Title editing (US1)**

- **FR-010**: The system MUST offer a pencil affordance to edit the title from a list
  row and from the detail panel, and MUST render titles read-only until that affordance
  is used.
- **FR-010a**: In the list the pencil MUST be revealed on row hover **or** keyboard
  focus, rather than drawn permanently on every row — the list is deliberately dense.
  Revealing it on focus as well as hover is required, not a refinement: a hover-only
  affordance cannot be reached from the keyboard at all. In the detail panel the pencil
  MUST be permanently visible, where there is one issue and no density cost.
- **FR-010b**: Revealing the pencil MUST NOT shift the row's layout. A user moving down
  the list MUST NOT see rows reflow as the affordance appears and disappears.
- **FR-011**: Committing a title from either surface MUST update the value shown on both
  surfaces when both are displaying that issue, without re-fetching the whole list and
  without changing scroll position, filters, sort, or page.
- **FR-012**: A blank or whitespace-only title MUST be rejected before any write, with a
  message, and with the entered value preserved.

**Field editing (US2)**

- **FR-013**: Fields whose accepted values are a closed set MUST be edited through a
  chooser offering exactly those values with the current value preselected, and choosing
  a value MUST commit it. This applies to **status**, **type**, and **priority**.
- **FR-014**: The values offered for **status** and **type** MUST come from the tracker's
  accepted values, not from a list hardcoded in the UI, so a workspace with custom
  statuses or types is editable and an unaccepted value is never offered.
- **FR-014a**: The FR-014 vocabulary MAY be read once and reused rather than re-read per
  request — it is tracker configuration, not issue data, and so falls under the same
  exemption as the workspace registry rather than needing an exception. It MUST be keyed
  to the workspace it was read from, because custom statuses and types are per-workspace
  configuration and one workspace's vocabulary MUST NOT be offered while editing
  another's. FR-014b's priority set is a constant and needs no cache.
- **FR-014b**: **Priority is the exception to FR-014**, and it is a limit of the tracker
  rather than a choice: `bd` reports its status and type vocabularies (`bd statuses`,
  `bd types`) but exposes **no equivalent for priority** — verified 2026-08-15 against
  `bd` 1.0.3. Priority is therefore offered as the fixed set **P0–P4**, which is what
  `bd update --priority` documents itself as accepting. This MUST be stated where the
  set is defined, so a later reader does not "fix" it into a tracker read that has
  nothing to read. If `bd` ever gains a priority vocabulary command, this requirement is
  the one to revisit and FR-014 absorbs priority.
- **FR-015**: Long-form fields — **description**, **design**, **acceptance criteria**,
  and **notes** — MUST be edited in a multi-line editor rendered in a monospaced face,
  seeded with the stored text including line breaks, MUST preserve those line breaks on
  write, MUST treat a newline keystroke as inserting a newline, and MUST commit only
  through an explicit commit affordance.
- **FR-016**: **Title** MUST be edited in a single-line text editor that commits on the
  enter key or its commit affordance.
- **FR-016g**: A single-line editor — title, assignee, label — that receives multi-line
  text MUST collapse its newlines and runs of whitespace into single spaces **in the
  editor, at the moment the text arrives**, leaving the collapsed result visible for the
  user to inspect, edit, or abandon before committing. It MUST NOT truncate at the first
  newline, MUST NOT store a value containing a newline, and MUST NOT normalize silently
  at write time — a value the user never saw is exactly the silent mangling this
  forbids.
- **FR-016a**: **Assignee** MUST be edited as an *open* set: the editor MUST offer the
  assignee values already in use in the active workspace as choices, MUST allow entering
  a value that is not among them, and MUST allow clearing the assignee. Unlike a
  closed-set field (FR-013) its options are a convenience, not the accepted values, so
  a typed value MUST NOT be rejected for being new.
- **FR-016b**: The suggestion lists behind every open-set editor (assignee, FR-016a;
  labels, FR-040) MUST be derived from the tracker at the moment the editor is opened
  and MUST NOT be cached between requests — unlike the closed-set vocabulary of FR-014a,
  these are derived from the issues themselves and go stale as soon as anyone assigns or
  labels anything. They MUST NOT be computed on a render that
  offers no editor, so viewing an issue costs no more than it does today.
- **FR-016c**: An open-set editor MUST remain usable when its suggestion list cannot be
  produced — the read failed, or the tracker returned something unparsable. It degrades
  to accepting a typed value. A convenience MUST NOT become a precondition for editing.
- **FR-016d**: There MUST NOT be a size threshold above which the suggestion read is
  skipped. It is attempted whenever an editor opens, on a workspace of any size, and
  unlike the list render it is paid only on an explicit user action. If measurement
  later shows it is felt, a time budget or the recency window of FR-016f is the lever —
  not an issue-count guess.
- **FR-016e**: Suggestions MUST be derived from the **full** issue set, every status
  included. A value in use only on closed issues is still part of the workspace's
  vocabulary, and a suggestion list assembled from the current view would offer a
  different set depending on which filters happened to be applied.
- **FR-016f**: A **recency window** on the suggestion read (for example, issues touched
  in the last 90 days) is permitted as a bound on its cost. If one is applied it MUST be
  a deliberate, stated tuning lever with its span recorded — never an unannounced
  narrowing. This is acceptable for suggestions and NOT for the list's filter controls,
  because a suggestion is explicitly a convenience that never rejects a typed value
  (FR-016a), whereas a filter control that omits a value in use silently produces an
  empty result the user cannot explain.
- **FR-017**: **Estimate** MUST be edited as a whole number of minutes, MUST reject a
  negative or non-numeric value with a message, and MUST allow being cleared.
- **FR-018**: The following MUST be displayed but MUST NOT be editable: the issue **id**;
  every **date** (created, updated, started, closed, due, deferred); **creator**;
  **owner**; the **comment**, **dependency**, and **dependent** counts; and the **close
  reason**, which is set at close time through FR-022 and cannot be amended afterwards.
- **FR-019**: **Dependencies, dependents, parent, and comments** MUST remain read-only in
  this feature, and their existing read-only presentation MUST be unchanged.

**Closing (US3)**

- **FR-020**: The detail panel MUST offer a close control adjacent to the status field
  for an issue that is not closed, and MUST NOT offer it for an issue that is closed.
- **FR-021**: Activating the close control MUST open a prompt for the **close reason**
  and MUST write nothing until that prompt is submitted. The prompt IS the confirmation
  step — there MUST NOT be a second one.
- **FR-022**: The close reason MUST be non-blank to submit, and MUST be recorded as the
  issue's close reason. The system MUST NOT close an issue with an empty or
  placeholder reason.
- **FR-023**: Dismissing or cancelling the prompt MUST write nothing, MUST leave the
  issue open, and MUST leave the panel exactly as it was.
- **FR-024**: A successful close MUST dismiss the detail panel, return the list to its
  full width, and leave the address no longer naming the closed issue.
- **FR-025**: A successful close MUST refresh the list. The refreshed list MUST apply
  the filters, sort, and page that were in effect before the close, so the closed issue
  is absent when those filters exclude closed issues and present, shown as closed, when
  they do not. Result counts and paging MUST reflect the refreshed set.
- **FR-026**: A successful close MUST be confirmed to the user in a message naming the
  issue, rendered in the notice region of FR-009a. The panel that would otherwise report
  the outcome is dismissed by FR-024 and the row may be gone by FR-025, so without this
  the user sees only two things disappear.
- **FR-027**: The status editor MUST NOT offer **closed** among its values — this is the
  one exception to FR-014, and it is what makes FR-021 enforceable. Closing is reached
  only through the close control, so every close carries a reason. An issue is still
  *reopened* through the status editor, which offers every non-closed value.
- **FR-028**: A close that the tracker refuses or that fails MUST leave the prompt open
  with the typed reason intact, stating what failed. It MUST NOT dismiss the panel, MUST
  NOT refresh the list, and MUST NOT be retried with an override.
- **FR-029**: Closing from the standalone full-page issue view — which has no list and
  no dismissible panel — MUST prompt for the reason the same way and then re-render that
  page in place showing the closed status, the reason, and the tracker-stamped close
  date.
- **FR-030**: An issue MUST be reopenable by choosing a non-closed status in the status
  editor.
- **FR-030a**: **Amended 2026-08-16 against measurement.** FR-030 originally required
  the close reason from a previous closing to remain visible until the issue was closed
  again. It is not satisfiable: `bd update --status <non-closed>` on a closed issue
  **clears both `close_reason` and `closed_at`** — verified against bd 1.0.3. Monocle
  holds no cache of issue data (Principle I.2), so it cannot display a value the tracker
  no longer holds, and caching one would be exactly the staleness that principle exists
  to prevent. The system MUST therefore show no close reason on a reopened issue,
  because there is none, and MUST NOT synthesise one. An `^:integration` assertion pins
  bd's current behaviour, so a future bd that preserves the reason fails there and this
  requirement can be reinstated.

**Creating (US4)**

- **FR-031**: The top navigation MUST offer a create control positioned immediately left
  of the workspace selector, on every page.
- **FR-032**: The create form MUST offer **title** (required), **type**, **priority**,
  **description**, **assignee**, and **labels**, with the tracker's own defaults
  preselected for type and priority. Type and priority MUST be closed-set choosers
  (FR-013) and assignee MUST be the same open-set editor as FR-016a — the workspace's
  existing assignees offered as choices, with a new value typeable.
- **FR-033**: A create MUST target the currently active workspace.
- **FR-034**: A blank or whitespace-only title MUST be rejected before any write, with a
  message and with entered values preserved. The form's title, assignee, and label
  inputs are single-line editors and MUST normalize pasted multi-line text per FR-016g.
- **FR-035**: On success, the form MUST close, the new issue MUST be shown in the detail
  panel, and the list MUST reflect the new issue. If the new issue does not match the
  applied filters, the system MUST say so in the notice region of FR-009a rather than
  appear to have created nothing.
- **FR-036**: On failure, the form MUST stay open with every entered value intact and
  MUST state what failed.

**Labels (US5)**

- **FR-037**: Each label shown in the detail panel MUST carry a remove affordance.
- **FR-038**: Removal MUST require an explicit confirmation that names the label being
  removed, and MUST write nothing until confirmed.
- **FR-039**: A confirmed removal MUST remove exactly that one label and MUST leave the
  issue's other labels unchanged.
- **FR-040**: The detail panel MUST offer an add-label affordance, including for an
  issue that currently has no labels.
- **FR-041**: The add-label editor MUST be an open set on the same terms as FR-016a: the
  labels already in use in the active workspace are offered as choices, a label that
  does not exist yet MUST be enterable, and a new label MUST NOT be rejected for being
  unseen. Its suggestion list is governed by FR-016b and FR-016c.
- **FR-042**: Adding a label MUST add exactly that one label, MUST leave the issue's
  other labels unchanged, and MUST NOT require a confirmation — it is not destructive
  and the remove affordance sits beside the result.
- **FR-043**: Adding a label the issue already carries MUST leave the issue carrying it
  exactly once and MUST NOT be reported as an error.
- **FR-044**: A blank or whitespace-only label MUST be rejected before any write, with a
  message.
- **FR-045**: After any label change the label display MUST re-render from the tracker's
  current labels.

**Cross-cutting**

- **FR-046**: The system MUST continue to serve only on the local machine and MUST NOT
  require authentication. There is one user; no permission model is introduced.
- **FR-047**: Changes made outside Monocle (CLI, another agent, another Monocle window)
  MUST be visible on the next render of a surface, with no cache to invalidate.
- **FR-048**: The set of unsaved editors MUST be bounded by what a person has actually
  opened — the system MUST NOT prepare editor state for fields the user has not chosen
  to edit.

### Key Entities

- **Issue**: One Beads issue. For this feature its fields divide into three classes:
  **editable** (title, status, type, priority, assignee, estimate, description, design,
  acceptance criteria, notes, labels), **read-only-shown** (id, all dates, creator,
  owner, close reason, counts, dependencies, dependents, parent, comments), and
  **derived by the tracker on write** (updated/started/closed timestamps, close reason
  when closing).
- **Field editor**: A user-opened, per-field editing session over one issue field.
  Carries the entered value, the value it started from — which is what FR-002a compares
  against at commit time, not merely a dirty flag — and whether it differs. Exists
  only between opening and committing or cancelling; nothing about it outlives the
  edit. Its editor kind is determined by the field: closed-set chooser, single-line
  text, whole number, or multi-line monospaced text.
- **Notice**: One short outcome message shown after a write — what happened and to
  which issue. At most one exists at a time; it is replaced or cleared by the next
  round-trip and belongs to the shell, not to any fragment.
- **New-issue draft**: The values entered in the create form before submission. Scoped
  to the active workspace, discarded on cancel, and preserved in place on failure.
- **Label**: A free-form tag on an issue. Added and removed one at a time in this
  feature, from a vocabulary that is suggested but not enforced.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: A user can correct a title from the list — from spotting it to seeing the
  saved value — in under 10 seconds and no more than three interactions (open, type,
  commit).
- **SC-002**: A committed change is visible to a concurrent reader of the tracker, and
  in the UI, within 2 seconds of the commit, on a workspace of 1000 issues.
- **SC-003**: A user can create an issue with a title, type, priority, and description
  in under 45 seconds without leaving the page they were on.
- **SC-004**: 100% of failed writes leave the user's entered text recoverable on screen;
  no failure path silently discards an edit.
- **SC-005**: When two fields of the same issue are changed from two places within the
  same minute, both changes are present afterward — 0% field loss from unedited fields
  being rewritten.
- **SC-005a**: When the same field of the same issue is changed from two places, the
  second writer is told before their write lands — 0 silent overwrites of another
  writer's value in a field a user was editing.
- **SC-006**: Committing an edit from the list changes no view state: scroll position,
  filter values, sort order, and page number are identical before and after, in 100% of
  commits.
- **SC-007**: Every field the tracker will accept a value for is either editable in the
  detail panel or explicitly listed as read-only in FR-018/FR-019 — no field is silently
  unaddressed.
- **SC-008**: No destructive action occurs without an explicit confirming step — a
  confirmation naming the label for removal, a required reason for closing; 0 unintended
  destructive writes in usability testing.
- **SC-009**: 100% of issues closed through Monocle carry a close reason written by the
  user — none carry a placeholder, and none are closed by a path that records no reason.
- **SC-010**: After closing an issue from a list filtered to exclude closed issues, the
  user can state what happened to it without scrolling, searching, or reloading — the
  panel's dismissal and the row's disappearance are always accompanied by a message
  naming the closed issue.

## Assumptions

Recorded because the description said "use your judgement". Each is a decision that can
be reversed without reshaping the feature.

- **Editable set**: title, status, type, priority, assignee, estimate, and the four
  long-form fields (description, design, acceptance criteria, notes), plus label
  removal. Dates are excluded because the description said so; identifiers, counts, and
  creator are excluded because the tracker computes them; **owner** is excluded because
  the tracker's update interface exposes no way to set it, and offering an editor that
  cannot save would be worse than showing it read-only.
- **Editor kinds by field**: closed value sets (status, type, priority) get dropdowns,
  assignee gets a dropdown of the values already in use that also accepts a new one,
  minutes get a number field, long-form gets multi-line monospaced editors, and title
  gets a plain text field. The description named type as a dropdown; status and priority
  are the same shape of field. Assignee is deliberately *not* a closed set — a tracker
  gains new assignees, and rejecting an unseen name would make the field unusable the
  first time anyone new picks up work.
- **Commit model**: dropdowns commit on choice (one gesture — that is what makes the
  close button's neighbour a "quick edit"); text and long-form editors commit only on an
  explicit action. Blur neither saves nor discards, because both behaviours lose work in
  a way users report as data loss.
- **Closing prompts for a reason, and the reason is required.** The tracker keeps a
  close reason and it is the only durable record of why work stopped. Left to itself the
  tracker fills it with the literal placeholder `Closed`, which is indistinguishable
  from data while saying nothing — so a prompt that accepted a blank would be worse than
  no prompt at all. The cost is that closing is two steps rather than one; the prompt
  doubles as the confirmation, so nothing else was added to pay for it. **To reverse
  this**, allow a blank submission and accept that those closes carry the placeholder.
- **Closing ends the session with the issue** — panel dismissed, list refreshed
  (FR-024, FR-025). This is the only write that re-fetches the list; everything else
  updates in place so the list cannot move under the user.
- **The status dropdown does not offer "closed"** (FR-027). Two paths to the same state
  with different side effects would be the surprise — and the two are not even
  equivalent: a status-editor close cannot carry a reason at all, so it would quietly
  produce closed issues with nothing recorded against them. One door in, asking why;
  the ordinary field editor for the way back out.
- **The close reason is set at close time and not editable afterwards.** The tracker
  offers no way to amend it on an already-closed issue; re-closing a reopened issue sets
  a fresh one. It stays in the read-only list (FR-018) for that reason, not because it
  is uninteresting. **Reopening discards it entirely** — measured, not assumed — which
  is why FR-030a amends the original requirement rather than the implementation working
  around it.
- **Labels are added one at a time from an open-set editor**, matching the assignee
  editor (FR-016a) rather than a free-text-only field: reusing the workspace's existing
  vocabulary is the common case, inventing a label is the necessary exception, and one
  control serves both. Adding takes no confirmation while removing does — the
  asymmetry is deliberate, since only one of the two loses information.
- **Suggestion lists need no cache and no exception to Principle I.** Feature 001
  already derives the type, assignee, and label filter dropdowns per request from the
  issues it just read; open-set editors do the same thing (FR-016b). The difference in
  cost is that a suggestion list needs a workspace-wide read where the detail panel
  today needs only the one issue — which is why FR-016b pays it **when the editor is
  opened**, an explicit user action, rather than on every panel render. FR-016c keeps
  the editor working if that read is slow or fails, so the convenience can be dropped
  under load without dropping the feature.
- **Status and type values are read from the tracker; priority values are not, because
  the tracker will not report them.** Status built-ins are open, in_progress, blocked,
  deferred, closed, pinned, hooked, and types come from `bd types` — both read rather
  than hardcoded so a workspace with custom statuses or types still works, at the cost
  of one cheap call each rather than a scan of the issues. **Priority has no such call**:
  `bd` offers `bd statuses` and `bd types` and nothing for priority, so P0–P4 is a
  constant in the UI (FR-014b). This is an asymmetry in `bd`, not an inconsistency in the
  spec, and it is written down so nobody tries to "fix" it later.
- **The status/type vocabulary may be cached; the assignee/label suggestions may not.**
  This is a distinction, not an inconsistency, and it needs no exception to Principle I:
  a vocabulary is the tracker's *configuration*, which I.2 already exempts in the same
  breath as the workspace registry ("a user-owned config file … is not issue data"). It
  changes when someone edits a config file, not when someone edits an issue. Assignee
  and label suggestions are the opposite — they are *derived from the issues themselves*
  and go stale the moment anyone anywhere assigns or labels something, which is exactly
  the staleness I.2 exists to prevent. Hence FR-014a caches one and FR-016b refuses to
  cache the other.
- **One user, one machine, no permissions.** Carried forward from feature 001: the
  server is local-only and unauthenticated, so "who may edit" is not a question this
  feature answers.
- **No undo.** The tracker keeps its own history; Monocle offers no revert beyond
  editing the field again. Confirmation on removal is the safety net.
- **Concurrency is checked in Monocle, because the tracker cannot check it.** Beads
  offers no compare-and-set, so FR-002a does a read-compare-write against the value the
  editor was seeded with. This is worth the extra read because the constitution's own
  premise is that the tracker is edited outside Monocle — by the CLI and by agents —
  between every pair of requests, so a concurrent change is the normal condition rather
  than an exotic one. Combined with FR-002 (write only changed fields), a conflict is
  reported only when two writers touched the *same* field. It narrows the race rather
  than eliminating it (FR-002b). **To reverse this**, drop FR-002a and accept
  last-write-wins.
- **Hover-or-focus reveal assumes a pointer-and-keyboard machine.** Monocle serves
  localhost on the user's own machine (FR-046), so a touch device with neither hover nor
  a keyboard is not a target. If that ever changes, FR-010a is the requirement to
  revisit — a permanently visible pencil (or a long-press) is the touch answer.
- **The list stays a viewer apart from titles.** Only the title is editable from a row;
  every other field is edited in the detail panel, so a row click still means "show me
  this".

## Out of Scope

- Editing dependencies, dependents, parent/child relationships, or comments; adding a
  comment.
- Deleting an issue.
- Bulk or multi-select edits.
- Editing due dates, deferral dates, external references, metadata, estimates in units
  other than minutes, or any tracker field the Requirements section does not name.
- Undo/redo, and any view of an issue's change history or a workspace activity feed —
  deliberately deferred and tracked as `monocle-4r7`, which records what the tracker
  can and cannot report.
- Editing issues in a workspace other than the active one.
- Any permission, ownership, or multi-user conflict model.

## Dependencies

- Feature 001's list, detail panel, and workspace registry — this feature extends those
  surfaces rather than introducing new ones.
- The Beads CLI's update, create, and **close-with-reason** operations, its reopen
  operation, and its reporting of the accepted values for status, type, and priority
  (FR-014). Verified 2026-08-15: closing with a reason records it; closing without one
  records the placeholder `Closed`; setting the closed status through the update
  operation records no reason at all — which is why FR-027 removes that path.
