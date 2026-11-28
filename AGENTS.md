# Engineering rules
No INTERNET permission, cloud SDKs or model downloads. Target <25,000,000 bytes per ABI, 30,000 media, 120 Hz on capable hardware. Never block browsing on AI. No destructive migrations or unverified media deletion. Keep main stable; PR and CI required. Do not claim benchmarks without evidence. Never commit secrets or personal media.

## Design and testing requirements
Use SOLID, small capability interfaces, immutable models, constructor injection and composition. Prefer Strategy for replaceable algorithms, Adapter for platform SDKs, Repository for data access, and explicit state machines for durable operations. Avoid speculative abstractions and global service locators. Every behavior change needs positive, boundary and failure tests. Every interchangeable implementation must pass the same contract suite. Test cancellation, concurrency, permission revocation, process death and stale revisions where relevant. Use JVM tests for domain logic, instrumented tests for platform adapters, migration tests for Room, and physical-device benchmarks for performance. No merge on failing CI. Coverage is evidence, not a substitute for assertions.

Architecture V3 is normative: docs/ARCHITECTURE-V3.md; it supersedes V2. Performance claims require measured release-device evidence. Keep native hot paths allocation-conscious and shared resource limits explicit.

Runtime RAM, CPU, wakeups and energy are mandatory performance constraints alongside APK size. Follow docs/RESOURCE-BUDGETS.md; benchmark resource lifecycle and avoid idle model residency, polling and unbounded caches.

Use a single permission-safe Room presentation catalog, lazy feature sessions and shared resource limits. No eager expensive feature initialization.
