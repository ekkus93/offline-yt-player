# GitHub Actions artifact policy

Actions **workflow artifacts** are uploaded only for tagged builds. Branch and
pull-request CI still executes normally and retains GitHub's standard job logs,
but no routine CI job invokes an artifact upload.

- Every `actions/upload-artifact` step checks `github.ref_type == 'tag'`.
  Even failure-evidence uploads are skipped for branch/PR runs.
- Workflows that upload artifacts also accept pushed Git tags via
  `push.tags: ['**']`; regular branch/PR triggers remain unchanged.
- When a Compose golden changes, Android smoke prints the changed PNGs into the
  job log as text, so they can be reviewed on any ref without an artifact. See
  [Reviewing changed goldens from a job log](#reviewing-changed-goldens-from-a-job-log).
- The deterministic Rust fixture workflow always writes its test summary to
  the job log and step summary. On tagged runs it may upload the compact summary.
  Uploading its large compiled dependencies requires an explicit
  `workflow_dispatch` using a **tag ref** with
  `upload_full_fixture_evidence=true`.
- `tests/test_actions_artifact_tag_policy.py`, invoked by CI governance,
  scans all workflow YAML files to prevent new unguarded upload actions.

GitHub Actions job logs, dependency caches (`actions/cache`), and GitHub
Release assets are distinct from workflow artifacts and are not deleted or
disabled by this policy. Existing artifacts must expire or be removed
separately; this policy only prevents future non-tag uploads.

## Reviewing changed goldens from a job log

The log holds a manifest (case name, byte length, chunk count, PNG file digest
and ARGB raster digest) followed by numbered base64 chunks. Only the fixed
golden fixtures listed in `scripts/verify_android_golden_exports.py` can be
printed. A PNG over 512 KiB or 4,194,304 pixels is not printed, and one log
carries at most 4 MiB of image lines (our own bound; the 20 screens measured in
December 2026 took well under half of it). `GOLDEN_PNG_LOG_BUDGET` can only lower
that. The printer and the extractor take these limits from
`scripts/golden_log_protocol.py`.

```sh
gh run view <run-id> --log > job.log
# If that file is empty, fetch the job's log instead:
gh run view <run-id> --json jobs --jq '.jobs[].databaseId'
gh api 'repos/{owner}/{repo}/actions/jobs/<job-id>/logs' > job.log
python3 scripts/extract_golden_pngs_from_log.py job.log <output-dir>
```

The extractor checks every image against the manifest, writes the complete ones,
names each missing, repeated, truncated or corrupt one, and exits non-zero if any
is incomplete. It refuses a log over 64 MiB and a marker line over 16 KiB, and
checks each manifest entry before keeping any of that case's chunks. A log from a
run whose goldens all matched holds no manifest, which it reports as a failure.
Neither script changes the job result: a failed export never hides
the golden failure.

If the printer reports `GOLDEN_PNG_INCOMPLETE`, or the log was cut off, collect
the rest in subsets. Name the cases, or give 1-based index ranges into the
fixture list (`1-10`, `player,13-16`). The fixed ranges `1-6`, `7-12`, `13-18`
and `19-24` cover all 24 cases; dispatch them one at a time, waiting for each to
finish, and extract every log into the same output directory:

```sh
gh workflow run android-smoke.yml --ref <branch> -f golden_png_cases=1-6
```

The index of a case is its position in the fixture list, so a range always names
the same cases. A dispatch prints only the selected cases that still fail their
comparison. Each dispatch runs the smoke lane again on the branch head, so compare the raster digests
with the first run's before treating the images as the same ones. Dispatching
while a run of the same commit is in progress cancels that run.
