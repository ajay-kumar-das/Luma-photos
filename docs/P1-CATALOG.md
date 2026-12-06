# Phase 1 media catalog

The Library reads Room through Paging. MediaStore owns the originals and determines which rows the app may see. The app never writes to MediaStore. No account, network, background service, disk thumbnail cache or AI runtime is part of the Library.

## Ownership and contracts

| Module | Responsibility |
| --- | --- |
| Core | Composite identity, provider revision, independent photo and video grants, sync strategy selection, calendar ranges and timeline positions |
| Data | Android permission and MediaStore adapters, Room migrations, staged synchronization, authorized date queries and a keyset Paging source |
| Engine | Phase 0 resource signals and cancellable native preview decoding |
| Feature | Library state and actions, saved media anchor and viewport offset, Paging grid and accessibility semantics |
| App | Process-owned Room database and writer, foreground observer, permission launcher and preview session |

Room uses one hot catalog row per `(volume, rowId)`. Provider version, media kind and added generation identify an incarnation on API 30 and newer. API 29 uses provider version, media kind and date added. A row stores a nullable modified generation, modified time, length, media type and effective capture time. Date taken falls back to date added and then the Unix epoch. Pending and trashed records are excluded from presentation. File paths, EXIF, display names and original bytes are absent. `sync_checkpoint` records version and generation independently for each volume and media kind. `scan_stage` belongs to the serialized writer. Its data survives abrupt process exit and is cleared before the next attempt.

Room exports schemas. The version 1 fixture lacks the chronological index. The registered 1 → 2 migration adds the index and preserves media, checkpoints and staged records. The 2 → 3 migration keeps the catalog and clears historical checkpoints that lack full-access provenance. The next authorized reconciliation rebuilds those checkpoints.

## Refresh and publication

```text
on resume, permission result, mounted-volume change or provider notification:
    hide immediately on permission, selection or mount changes
    keep the current full-access pager for ordinary content changes
    coalesce notifications in a fixed window with one pending refresh
    read current grants by kind and acquire the shared writer
    revoke full checkpoints for selected and denied kinds, including detached volumes
    clear interrupted stage
    snapshot mounted volumes and provider version/generation
    hide the current pager if its authority versions or volumes have changed
    for each mounted volume and granted kind:
        full / new epoch / API 29: stage complete detail scan
        full / newer generation in the same epoch: stage complete IDs and changed detail rows
        full / same epoch and generation on API 30+: validate and reuse the committed catalog
        selected: stage only rows returned for the current OS selection
    in one Room transaction:
        validate grants, observer epoch, mounted volumes and provider snapshots
        reconcile absent IDs only for complete full-access scans
        update changed composite identities and insert new ones
        invalidate a full checkpoint if selected data displaces a row from its kind
        store full-access checkpoints and clear stage
        repeat boundary checks
    keep the same pager for the same validated full-access view
    let Room invalidate it after real metadata changes
    after an unqueued stale scan, retry once and wait for the next signal
```

The selected token scopes Paging membership to one validated selection. A selected scan leaves absent rows intact and clears full checkpoints for its kind. Denial clears checkpoints without reading MediaStore. A later full grant therefore starts an authoritative scan even when provider generation stayed constant. A permission transition that occurs entirely while the app is stopped cannot write selected data into the catalog. A removed volume is hidden while detached, and the next mounted scan checks its version before use. The Phase 0 preview session checks the live grant for the requested media kind, provider epoch, row incarnation and revision on native admission and publication. Catalog previews query and decode through the expected Images or Video collection. The cache key carries the same identity. Decode concurrency is bounded and the session closes on pause. Paging and staging work honor structured cancellation. A provider query receives an Android cancellation signal, including during cursor iteration. There is no periodic wakeup.

The writer stages at most one scan cycle on disk. At most one batch of 256 provider rows is handed across the adapter boundary at a time. Catalog publication and checkpoint advancement happen together. Checkpoint revocation is durable before restricted scans begin. A scan with a null cursor, unstable ID sequence, read exception or failed final boundary check cannot commit reconciliation. API 29 exposes no per-volume generation or atomic provider snapshot. Complete scans use before/after provider version and foreground observer fencing. A provider-side transition that delivers no notification and keeps the same version cannot be detected atomically on API 29. On API 29, a reused ID with the same kind, provider version, date added, modification time and size cannot be distinguished from its predecessor using platform metadata.

The launcher uses a single activity instance to keep one foreground selection token and preview session. The first library screen waits for a validated catalog commit and shows an indexing state. This chooses atomic authorization and consistency across volumes over progressive first-import publication. The first committed page is ordered newest first.

## Timeline, Paging and future features

All Photos uses the chronological index with capture time descending, volume ascending and row ID descending. Keyset queries page in both directions and use the composite identity to resolve a refresh anchor. Missing or inaccessible anchors use the closest available capture time. Equal distances choose the newer candidate. Years, Months and Days advance to the next occupied half-open calendar range and use the same index for representative selection and counts. The representative is the first accessible item in chronological order. Calendar windows come from local dates in the active time zone, including leap days, daylight-saving gaps and overlaps. The UI saves an incarnation-aware media anchor and a fractional viewport offset. Paging resolves the saved viewport on grouped refresh and carries the resolved identity alongside the first representative. The ViewModel applies it when the request still matches the saved anchor. A valid intra-group anchor survives level changes. A missing or replaced anchor is updated even when its fallback remains in the same bucket.

The initial Paging configuration uses 60 items per page, 120 on refresh, 30 items of prefetch and a best-effort retention limit of 300 items. Placeholders are disabled. Initial refresh loads two pages, and the retention limit allows five pages under ordinary scrolling. Keyset access avoids deep offsets. Aggregated loads use at most three indexed SQL statements per bucket with bounded result sets. The values are exercised by the synthetic test suite. Device resource validation remains in issue #8.

Future album membership can reference the composite identity in a separate Room table. OCR, face and search indexes can join through identity and check revision at commit. Editing recipes can key off media identity and source revision while preserving the original. Paging observes the hot media table. A cold-table schema change or analysis update therefore does not need to invalidate a grid generation. Continuous pinch, focal-point transitions and thumbnail sizing remain in their assigned later phases.

## Verification

The existing CI jobs retain architecture, static analysis, Kotlin coverage and release APK checks. Phase 1 adds API 29 and API 34 Android jobs for Room, migrations, real provider access, recovery, synthetic scale and Compose semantics. The synthetic harness generates 30K, 50K and 100K rows in bounded batches and reports committed database bytes, scan throughput, deep-page P95 and day-page latency. It times the initial import, unchanged refresh and single-row delta separately. The delta includes the authoritative ID sweep. The 50K workload also compares 128, 256 and 512 row batches. Deep loads compare 80 and 120 items. A sustained scroll verifies contiguous keys and dropped distant pages. Throughput excludes actual device media I/O. Physical resource and device behavior validation remain tracked in [issue #8](https://github.com/ajay-kumar-das/Luma-photos/issues/8).

## Library timeline navigation

The Library owns one active Room-backed timeline pager. Years, Months and Days query calendar buckets in the current time zone. Both All Photos densities share their pager. A date-card tap opens the next level on the card’s media identity. Back unwinds the bounded period history.

Two fingers capture a rendered key above the replaceable grid. Span changes drive a presentation-layer scale between level thresholds. A held gesture can reverse. Grid measurement and thumbnail target sizes change at stops. A change of grants or zone disposes this gesture owner. Room resolves a missing anchor to the nearest authorized timestamp. At a catalog boundary the grid clamps placement to the available rows.

Physical 60/120 Hz frame times, CPU, memory and energy still require controlled release runs on generated media under issue #8.

The saved presentation state includes the last committed All Photos density. Period Back history belongs to the current foreground ViewModel, grant scope and calendar zone. Configuration recreation may reuse that history while authorization is unchanged. A new ViewModel starts with an empty Back history and re-resolves its saved viewport against authorized rows. Denial, a failed access check or a different scope or zone discards the old browser history.

## Date scrubber

Jump to date opens a calendar-day slider for the current grant and mounted volumes. Previous day and Next day support precise selection by keyboard or accessibility action. Dragging changes the local date label. Go to date opens an item on that day at the current timeline level. If the day is empty, the nearest authorized timestamp to local midnight wins, with the newer item winning an equal-distance tie. Cancel or Back discards the draft.

Opening the dialog reads the two authorized range endpoints in one Room transaction. Committing performs one forward seek and, only for an empty day, one backward seek. Each statement takes at most one candidate per permitted volume and media kind using the full or selected-membership date index. The outer ordering only merges those candidates. Schema 4 adds both indexes, which incur storage and index maintenance on catalog writes.

The foreground session checks the captured publication and live grants before returning metadata. The dialog owns its cancellable lookup and verifies that the pending date and navigation ticket still match. Only the committed media position enters saved state. The existing pager refreshes from that position and uses its usual identity and deletion fallback. Dismissing, changing selection or losing the presentation scope abandons the draft.

Acceptance includes rendered deep navigation among 30,000 generated entries, zero new lookups and thumbnail requests during preview, one pager, sparse and restricted grants, deletion, local calendar boundaries, competing intents and scope changes. APK and emulator evidence accompany the PR. Physical frame time and energy measurements remain under issue #8.
