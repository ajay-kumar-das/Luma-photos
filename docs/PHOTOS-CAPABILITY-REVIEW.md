# Proposed decisions for media capabilities and export

Review baseline `094b868fe959f1f4b7ebee7c73d53c3c143d15df`. These proposals apply when their owning features are implemented. Neither requires a new module, a permission change, or a dependency for the ongoing still-viewer work.

## 1. Resolve each media action at use

A MIME type is a browsing hint. The adapter for the requested operation should distinguish an absent field, unsupported format or operation, inaccessible source, and failed read. Cancellation propagates. A missing EXIF tag is ordinary absence. A redacted or missing coordinate gives the UI no location to publish. The app should never infer why a provider omitted a tag. Keep cold metadata out of grid projections. Resolve playback, editing and motion components independently so failure of one leaves available actions usable.

Use the existing media incarnation, revision and access epoch at open and publication. A playlist is a scoped ordered query plus a current anchor with bounded neighbors. Reauthorize when advancing, close descriptors and release the player and its lease on exit or revocation. Test mixed still/video grants, revocation during prepare, unsupported codecs and cancellation during navigation.

For Android folder collections, use an authorized provider's volume and relative parent where available. Handle absent parents and equal names on different volumes. Re-evaluate membership after moves and reselection. A folder is a derived view, separate from a user album. Test that browsing and inspecting ordinary media work with the existing grants, including selected-only access.

## 2. Keep local annotations distinct from exportable metadata

If an approved feature stores a user label or correction, bind it to the source incarnation in a cold local table. Keep user input distinct from inferred values carrying model version and source revision. Replacement of a provider row must never transfer a label to another asset. A model rerun must preserve a user's correction. Scope every read and purge inaccessible derived indexes under the existing privacy contract. Exercise upgrades from populated supported schemas and provider row reuse before shipping persistence.

At the system share boundary, distinguish handing off an original from producing a metadata-limited derivative. Communicate what each action can disclose. Keep local labels, OCR, face assignments and vault state out of exported metadata. When promising location removal, verify the output container, including embedded previews and companion media where applicable. If the adapter cannot fulfill that promise, return an unavailable action. Preserve originals, limit read grants to the exported URI, clean interrupted output and recheck access before handoff. Test actual recipient-visible bytes and grants after cancellation, revocation and export failure.
