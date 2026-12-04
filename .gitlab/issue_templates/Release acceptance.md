<!-- Release acceptance issue, work item #1348. One issue per release candidate:
the candidate is the set of first-parent units selected by `release plan` for
promotion. The maintainer works top to bottom; every check needs a link or a
checkmark, and an unchecked row blocks acceptance. -->

## Scope

<!-- What is being accepted: the milestone(s) selected for this release and the
promotion MR that carries them into `stable`. List excluded units (blocked,
master-only) so the scope is explicit. -->

- Milestone(s):
- Promotion MR:
- Excluded units and why:

## Evidence

<!-- The candidate must be testable as a concrete build. Record the rolling
publication the candidate was verified on and the immutable plan. -->

- Rolling SHA:
- Rolling version (x.y.IID):
- Plan digest:
- Package artifacts:
- Acceptance test protocol and results:

## Checks

- [ ] All selected units are merged to master with semi-linear history
- [ ] `mr_gate` passed on every unit MR (milestone present on the MR or a linked work item, and open)
- [ ] Version reconciliation at fixpoint (POM x.y matches master, no pending bump)
- [ ] Rolling publication green: package registry, GitHub prerelease, docker `:volvox`
- [ ] Statistics disabled in CI (`JIPIPE_DISABLE_STATISTICS=1`)
- [ ] Acceptance test run recorded (protocol and results linked under Evidence)
- [ ] No open `Release blocker` issue for this milestone

## Maintainer readiness decision

<!-- The decision is recorded by applying the release::ready label and merging
the promotion MR; release::published follows the stable publication. -->

- [ ] Approved for promotion to `stable`
- Decision notes:
