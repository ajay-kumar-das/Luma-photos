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

Room uses one hot catalog row per `(volume, rowId)`. Provider version and added generation identify an incarnation on API 30 and newer. API 29 uses provider version and date added. A row stores a nullable modified generation, modified time, length, media type and effective capture time. Date taken falls back to date added and then the Unix epoch. Pending and trashed records are excluded from presentation. File paths, EXIF, display names and original bytes are absent. `sync_checkpoint` records version and generation independently for each volume and media kind. `scan_stage` belongs to the serialized writer. Its data survives abrupt process exit and is cleared before the next attempt.

Room exports schemas. The version 1 fixture lacks the chronological index. The registered 1 → 2 migration adds the index and preserves media, checkpoints and staged records. Version 2 is the first catalog shipped by Phase 1.

## Refresh and publication

```text
on resume, permission result, mounted-volume change or provider notification:
    invalidate visible access epoch and drop the old pager
    coalesce notifications into one pending refresh
    read current grants by kind and acquire the shared writer
    clear interrupted stage
    snapshot mounted volumes and provider version/generation
    for each mounted volume and granted kind:
        full / new epoch / API 29: stage complete detail scan
        full / newer generation in the same epoch: stage complete IDs and changed detail rows
        full / same epoch and generation on API 30+: validate and reuse the committed catalog
        selected: stage only rows returned for the current OS selection
    in one Room transaction:
        validate grants, observer epoch, mounted volumes and provider snapshots
        reconcile absent IDs only for complete full-access scans
        update existing composite identities and insert new ones
        store full-access checkpoints and clear stage
        repeat boundary checks
    publish a pager only while the same foreground access epoch is current
```

The selected token scopes Paging membership to one validated selection. A selected scan never reconciles absent rows or advances the full checkpoint. A removed volume is hidden while detached, and the next mounted scan checks its version before use. The Phase 0 preview session checks epoch and MediaStore revision on both sides of decode, limits concurrency, and closes on pause. Paging and staging work honor structured cancellation. A provider query receives an Android cancellation signal, including during cursor iteration. There is no periodic wakeup.

The writer stages at most one scan cycle on disk. At most one batch of 256 provider rows is handed across the adapter boundary at a time. The main catalog and checkpoints change together. A scan with a null cursor, unstable ID sequence, read exception or failed final boundary check cannot commit reconciliation. API 29 exposes no per-volume generation or atomic provider snapshot. Complete scans use before/after provider version and foreground observer fencing. A provider-side transition that delivers no notification and keeps the same version cannot be detected atomically on API 29. Date-added values can also collide for reused IDs within one second on that API.

The launcher uses a single activity instance to keep one foreground selection token and preview session. The first library screen waits for a validated catalog commit and shows an indexing state. This chooses atomic authorization and consistency across volumes over progressive first-import publication. The first committed page is ordered newest first.

## Timeline, Paging and future features

All Photos uses the chronological index with capture time descending, volume ascending and row ID descending. Keyset queries page in both directions and use the composite identity to resolve a refresh anchor. Missing or inaccessible anchors use the closest available capture time. Equal distances choose the newer candidate. Years, Months and Days advance to the next occupied half-open calendar range and use the same index for representative selection and counts. The representative is the first accessible item in chronological order. Calendar windows come from local dates in the active time zone, including leap days, daylight-saving gaps and overlaps. The UI saves an incarnation-aware media anchor and a fractional viewport offset. The anchor can survive a change of timeline level without becoming the bucket representative.

The initial Paging configuration uses 60 items per page, 120 on refresh, 30 items of prefetch and a best-effort retention limit of 300 items. Placeholders are disabled. Initial refresh loads two pages, and the retention limit allows five pages under ordinary scrolling. Keyset access avoids deep offsets. Aggregated loads use at most three indexed SQL statements per bucket with bounded result sets. These values remain provisional pending verification on the workloads in the test suite and physical-device measurements.

Future album membership can reference the composite identity in a separate Room table. OCR, face and search indexes can join through identity and check revision at commit. Editing recipes can key off media identity and source revision while preserving the original. Paging observes the hot media table. A cold-table schema change or analysis update therefore does not need to invalidate a grid generation. Continuous pinch, focal-point transitions and thumbnail sizing remain in their assigned later phases.

## Verification

The existing CI jobs retain architecture, static analysis, Kotlin coverage and release APK checks. Phase 1 adds API 29 and API 34 Android jobs for Room, migrations, real provider access, recovery, synthetic scale and Compose semantics. The synthetic harness generates 30K, 50K and 100K rows in bounded batches and reports committed database bytes, scan throughput, deep-page P95 and day-page latency. The 50K workload also compares 128, 256 and 512 row batches. Deep loads compare 80 and 120 items. A sustained scroll verifies contiguous keys and dropped distant pages. Throughput excludes actual device media I/O. Physical resource and device behavior validation remain tracked in [issue #8](https://github.com/ajay-kumar-das/Luma-photos/issues/8).
