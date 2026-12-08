# Coach memory retrieval v2

Date: 2026-12-09. This note describes the query-aware retrieval slice implemented on top of the local Coach memory v1 store. It is not the complete proposed memory lifecycle in `COACH_MEMORY_FRONTEND_SPEC.md`.

## Scope

- Android and PWA continue to keep memory locally; there is no new hosted store, sync, export, or model-based memory extractor.
- Records receive an optional domain: `food`, `fitness`, `routine`, or `general`. Older records without a domain are interpreted as `general`; the field is optional in the local schema for backward compatibility.
- The editor lets users choose a domain when saving a preference or dated phase. Domain is immutable while editing a record; create a replacement in the intended domain instead.
- Same-key phase overrides suppress a preference in the same domain; a domain-specific phase also shadows a legacy/general baseline for that topic in matching requests, without suppressing it in unrelated domains. A general phase yields to a matching more-specific phase. Forgetting a topic clears its history within the selected domain, not a same-named topic elsewhere.

## Retrieval algorithm

For each Coach turn:

1. Read a single local memory snapshot and capture its revision/time context key.
2. Reject memory context when the global memory switch is off. Exclude paused, non-active, and expired records; apply phase-over-baseline precedence within the request's eligible domains.
3. Infer zero or more broad request domains from a deterministic domain keyword list. When the query has an explicit domain, exclude incompatible domain records while keeping `general` records eligible.
4. Match the user query against the user-authored topic only. Use normalized exact-topic matches, CJK bigrams, ASCII tokens, and a small explicit alias list for common nutrition terms (for example breakfast/早饭 and coriander/芫荽). Record body text is not used to create accidental broad matches.
5. Rank by exact-topic boost, then topic-token overlap, then stable record ID. Select at most six entries and at most 2,400 combined topic/value characters. The limits are deterministic and do not depend on a model call.
6. Serialize only selected entries as data, with topic, value, kind, domain, expiry, and source. Production Android and PWA turns use the same query and captured time for selection and prompt assembly. Existing revision guards still reject stale in-flight replies.

After a successful turn, both clients show the most recent selected memory list as “provided to the model context,” with a note that this is not proof the model used each item. A memory change clears that visible list in the PWA; Android keeps the last completed request's list as request history for the current screen.

This is lexical retrieval, not semantic search. A paraphrase with no shared topic term or explicit alias intentionally returns no record. The UI should encourage descriptive topics and users can still manage records offline.

## Mock evaluation

Shared fixture: `testdata/parity/coach_memory/retrieval-evaluation.json`.

- **Normal (10):** topic hit, alias hit, food/fitness domain selection, unrelated query, disabled memory, expired and paused rows, phase expiry restoring the baseline, and an English word match inside a longer query.
- **Challenge (6):** semantic-only paraphrase, cross-domain leakage pressure with a general fallback, multi-domain requests retaining uncovered general context, deterministic entry cap, character budget, and an instruction-like value containing JSON control characters.
- Android and JavaScript tests read the same fixture and assert selected IDs in order. No real account data, provider credentials, network request, or model output is involved.
- Additional tests cover legacy records with no domain and independent replacement/forgetting across domains.

## Boundaries and next work

This slice does not add confidence/provenance references to source messages, per-category privacy permissions, persistent request manifests, experience memory, automatic candidate extraction, semantic embeddings, or cross-device sync. It also retains the current conservative context boundary: a memory revision change invalidates prior conversation context. These should be separate reviewed increments rather than silently implied by the retrieval feature.

## Validation

- PWA memory suite: 12 Node tests passed, including the original 15 shared retrieval cases; changed JavaScript files pass `node --check`.
- Android targeted unit suite: 10 tests passed across `CoachMemoryTest`, `CoachMemoryRetrievalTest`, and `CoachMemoryContextTest`.
- Shared schema and evaluation JSON parse successfully; `git diff --check` passes.
- PWA TypeScript check was unavailable because `tsc` and `devenv` are not installed in this environment. No full-app regression, visual/device review, or APK build was run; those remain with the designated packaging/review agent.
