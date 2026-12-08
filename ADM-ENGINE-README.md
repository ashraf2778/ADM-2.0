# ADM 2.0 — Engine final review package

This package contains the reviewed replacement sources and a storage-publication regression test.

## Files to install

| Package path | Replace in ADM 2.0 |
|---|---|
| `app/src/main/java/com/ashraf/adm/engine/segment/SegmentTransferEngine.kt` | Same path |
| `app/src/main/java/com/ashraf/adm/engine/storage/DownloadStorage.kt` | Same path |
| `app/src/test/java/com/ashraf/adm/engine/storage/DownloadStoragePublicationTest.kt` | Same path (new test) |

## Important integration requirements

The sources expect the existing ADM 2.0 types and APIs:

- `DownloadDao` in `com.ashraf.adm.data.dao`, including `getParts`, `resetDownloadParts`, `updatePartProgress`, `updateProgress`, `updateStatus`, and `updateDownload`.
- `DownloadEntity` and `DownloadPartEntity` in `com.ashraf.adm.data.entity`.
- `HttpResourceInfo` and `HttpResourceInspector` in `com.ashraf.adm.engine.network`.
- `ByteRange` and `SegmentPlanner` in `com.ashraf.adm.engine.segment`.
- `StorageDirectories` and `StorageResolver` in `com.ashraf.adm.engine.storage`.
- OkHttp 4.12.0, kotlinx-coroutines, and JUnit 4.13.2.

`DownloadStoragePublicationTest` uses the existing `StorageDirectories`, `StorageResolver`, and `DownloadEntity` definitions.

## Final review changes

- Reload Room part rows after transfer before validating and merging; no stale immutable part snapshots are used for merge.
- Validate the final part count, indices, byte ranges, checkpoint lengths, and on-disk files against the exact segment plan.
- Store the actual planned connection count, not merely the requested count.
- Retry a Range-ignored response as a fresh single-connection transfer after re-inspecting the resource snapshot.
- Cancel OkHttp calls when the coroutine is cancelled, and preserve cancellation instead of marking the download FAILED when OkHttp reports cancellation as an I/O error.
- Require matching resource validators on responses; parallel Range mode is disabled when no usable validator is available.
- Use a SHA-256 publication receipt, detect conflicting staged content, and recover a previously published output before making another network request.

## Verification status

The source was statically reviewed and whitespace-checked while assembling this package. The Android Gradle build, Room integration, MockWebServer transfer tests, and on-device tests have **not** been run as part of this package assembly. Do not treat this ZIP as a CI-green release. Run the repository's GitHub Actions workflow before installing an APK.
