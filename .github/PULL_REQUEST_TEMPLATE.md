## What this changes

<!-- One change per pull request. Link the issue if there is one. -->

## Clean-room check

- [ ] Every contract behavior in this change comes from a public source
      (named below), or this change adds no contract behavior.
- [ ] No personal data, device captures, run evidence, credentials, or
      internal identifiers are included.
- [ ] If a bridge method changed, its row in `docs/CATALOG.md` is updated
      (real / mock / log-only) in this pull request.

Public source:

## Verification

<!-- Commands run, device used, exit codes. "It builds" is not verification
     for bridge behavior. -->

- [ ] `tools/scrub-check.sh` prints `SCRUB OK` (exit 0)
- [ ] Build: `cd android && ./build.sh`
- [ ] Checks run:
