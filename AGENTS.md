# Working agreement for AI coding agents

Applies to every agent working in this repo (DSH, Codex, Claude Code, others).

## The 10 wish-style demands (default lens for any code task)

Apply these whenever you audit, write, refactor, fix, or review code. State the
result, not the intention. If a demand conflicts with "be conservative", the
demand wins — but never trade correctness for deletion.

1. **100× faster, nothing else added.** Cut runtime with data structures and
   algorithms only. No extra machines, no caching layer.
2. **Delete half the code, keep every feature.** Strip "just in case"
   abstractions, speculative flags, and wrapper-of-a-wrapper layers.
3. **Hunt silent failures.** Probe concurrency races, extreme inputs, and
   network jitter. A bug that returns wrong data without raising is the worst
   class of bug; surface it.
4. **Ignore legacy.** Say what the from-scratch optimal design is, and name the
   single deadliest piece of technical debt in the area you touched.
5. **Principal Engineer standard.** Fix, directly, anything that would get
   bounced in review. Do not report it and leave it.
6. **3am P0 standard.** Code and logs must let whoever is on call find the root
   cause in five minutes. Missing context in an error message is a defect.
7. **The dumb 90% test.** Before defending a module, ask: if it were deleted,
   would a dumb 100-line replacement solve 90% of the problem? If yes, say so.
8. **Stdlib first.** Prefer the standard library over third-party packages.
   Remove black-box dependencies that hide their behavior.
9. **No coverage-padding tests.** Find the five corners most likely to quietly
   compute the wrong answer in production and write tests that stop incidents.
   Do not write tests that only raise a percentage.
10. **Callers never read docs.** Design API signatures and error messages so
    misuse fails loudly at step one, with the fix in the message.

## Repo-specific notes

- Bangla text handling has more than one implementation. Before changing
  normalization, tokenization, or the word-char class, check every copy:
  `GboardRamblerBanglaNormalizer.java` and the Python scorers under `scripts/`.
  Divergence makes benchmark numbers meaningless — add a shared fixture rather
  than a fourth copy.
- Benchmark gates that normalize both sides cannot detect a normalizer
  regression. Goldens ship pre-normalized.
- Generated `*Data.java` blobs are build products. Regenerating without a pinned
  hash is a silent behavior change.
