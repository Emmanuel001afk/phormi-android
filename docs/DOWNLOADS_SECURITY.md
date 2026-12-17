# Download request security

Phormi's browser download service uses request headers from the download URL itself.
Cookies are queried for that destination URL only; cookies from the referring page are
never used as a fallback. This avoids forwarding a signed-in site's cookie to a linked
file host, including over cleartext HTTP.

Redirect handling is explicit. Credentials, cookie headers, `Referer`, and `Origin` are
retained only for a same-origin redirect. A cross-origin redirect or HTTPS-to-HTTP
downgrade drops them before the next request. Redirects are limited to ten hops.

Download records keep ordinary headers only. Cookie, authorization, token, session,
CSRF, secret, origin, and referrer headers are held in process memory while a transfer
is active and are not written to the download preferences. They are removed from
legacy records the next time those records are read. If Android kills Phormi while an
authenticated transfer is paused, its in-memory credentials are lost; resume may require
starting the download again from the page. This is intentional rather than persisting
session credentials in a plain preferences file.

Range recovery is bounded. A 416 or a mismatched 206 response truncates the partial
file and permits one clean retry without a byte range. A second invalid range response
fails instead of recursively retrying or appending unverified bytes.

## What the user is told

A request that produces no download has to say so. `PhormiDownloadEngine.enqueue` used to
return nothing, so the browser toasted "Download queued · tap ↓ to follow progress" for
every request - including an address its own network policy refused and a file that was
already on its way - and the user was left waiting on a row that never appeared.

`enqueue` now returns a `PhormiDownloadQueuePolicy.Outcome`: `Queued`,
`AlreadyDownloading(title)`, `Refused(reason)`, `NotQueued(reason)`, or `Delegated` (a
`blob:`/`data:` URL, which the browser's own saver handles and reports for itself).
`PhormiDownloadQueuePolicy.message(outcome)` supplies the wording, and every outcome except
`Delegated` produces a non-blank message - a long file name is shortened at a word boundary
so the point still fits the toast. The policy is a pure object with its own JVM test
(`PhormiDownloadQueuePolicyTest`) for exactly that reason: the wording is the contract, and
a silent branch is the bug.

The same pass removed a dead silent failure next to it. The engine reached MainActivity's
saver for `blob:`/`data:` URLs by reflecting on a three-argument `startDownload` signature;
that function takes six parameters with defaults, which Kotlin compiles to one full-arity
method plus a synthetic bridge, so the lookup always threw and `runCatching` swallowed it.
It now calls `MainActivity.startLocalDownload` directly.

## Names in the public folder

From Android 10 the destination is a MediaStore row and the provider resolves a name
collision itself. On Android 8 and 9 (`minSdk` is 26) the engine writes straight into the
public Downloads folder, where a second download of the same name truncated the first one:
a file the user already had was destroyed by a file they never asked to replace, and nothing
in the browser said so, because both rows showed the same title.

`PhormiDownloadNamingPolicy.uniqueFileName(candidate, isTaken)` returns the name itself when
it is free and `report (1).pdf`, `report (2).pdf` otherwise - MediaStore's own suffix shape,
so a phone upgraded from 9 keeps producing the names the user has always seen. Names are
compared trimmed and case-folded, because the public folder can sit on a case-insensitive
filesystem where `Report.pdf` really would replace `report.pdf`; being conservative there
costs an occasional extra ` (1)` and never costs a file. A suffix never pushes a name past
`MAX_NAME_LENGTH`. If every suffix up to `MAX_SUFFIX` is taken the function returns nothing
and the download fails with "Phormi could not create the file in Downloads" - failing is the
honest answer there, writing over a file the user has is not.

## Failures that cannot be waited out

An `IOException` in the transfer loop usually means the connection dropped, and the right
response is to keep the row waiting and try the same byte range again. It can also mean the
storage is full, the Downloads folder cannot be written to, the destination could not be
created, or the site redirected in a loop - none of which a retry fixes. Treating those as
network problems kept a foreground service and its notification alive for a transfer that
was already over, and told the user to wait for a connection that was fine.

`PhormiDownloadFailurePolicy.classify(failure)` walks the cause chain (an errno usually
arrives on a cause, not on the outer message) and returns a reason in the user's words, or
nothing when waiting is genuinely the right answer. Storage beats everything; a
network-shaped failure - `UnknownHostException`, `ConnectException`, `SocketException`,
timeouts, EOF, SSL - then beats the permission rules, because `SocketException: EACCES` is a
refused connection rather than an unwritable folder. A permanent failure ends as `FAILED`
with that reason on the row and in a notification. It is not a dead end: the partial file is
kept, so Retry resumes from the byte it reached once the user has freed space.

## Progress on disk

The persisted download list is a recovery snapshot, not a progress bar. The transfer loop
reports the bytes it has moved every `TICK_MS`, and those reports go into the engine's
in-memory list, which is what the Downloads screen, the browser badge and the transfer
notification read - so the numbers the user watches still move at that speed. Disk sees
them on `PhormiDownloadProgressPolicy`'s heartbeat instead, at most every
`PERSIST_INTERVAL_MS`.

Progress is the only change disk can wait for, because resume never reads it:
`PhormiDownloadResumePolicy.resumeOffset` takes the length of the partial file, so a
snapshot a few seconds behind costs no re-downloaded bytes and no wrong state after a
restart. Everything that decides what a restarted browser would do - a state change, the
destination, the validators, a row added or removed - is written when it happens, and such
a write carries the latest progress with it and re-arms the heartbeat. The engine also
flushes before the transfer service goes away (`maybeStop`, `onDestroy`), so the snapshot
is only ever behind while a transfer is genuinely running.

Writing on every tick was the old behaviour and it was expensive in the wrong place: each
tick parsed the whole download history twice - once to find the row, once to write it back
- and serialized it once, all under the single lock that the UI thread also needs for the
badge and for the Downloads screen's poll, with a full-blob `apply()` queued for Android to
wait on at lifecycle transitions. A read now hands back the parsed list until the stored
snapshot changes, which the engine detects by comparing the preferences string by identity
rather than by value.

## Interrupted transfers

A record in `QUEUED` or `RUNNING` is a promise that a worker is transferring it. The
service keeps that promise itself when Android recreates it (`onCreate` re-attaches every
persisted active record) and when Android 15 ends a background transfer early
(`onTimeout` pauses the record with the reason recorded on it).

Android does not always recreate the service - a force-stop or a swipe-away usually does
not - and then the promise has nobody behind it: the browser badge would keep counting a
download that is not happening and the Downloads screen would show a progress bar that
never moves. `PhormiDownloadResumePolicy.isStranded(state, serviceLive)` is the single
decision for that, and `PhormiDownloadEngine.reconcileInterrupted(context)` hands stranded
records back to the service. The browser calls it when it is resumed and the Downloads
screen calls it before it lists anything, both foreground moments, because resuming starts
a foreground service and Android 12+ refuses that from the background. Re-attaching is a
`Range` request against the partial file, so no already-downloaded bytes are paid for
twice. Paused, failed, cancelled and completed records are never stranded: a paused
download is waiting for the user, not for a worker.

JVM regression coverage lives in `PhormiDownloadRequestPolicyTest` and
`PhormiDownloadResumePolicyTest`, `PhormiDownloadQueuePolicyTest`,
`PhormiDownloadFailurePolicyTest`, `PhormiDownloadNamingPolicyTest` and
`PhormiDownloadProgressPolicyTest`; these tests validate
the pure policy decisions, including which states count as stranded, what each queue outcome
says to the user, which I/O failures are worth waiting out, how a name collision in the
public folder is resolved, and which changes to a download have to reach disk immediately. A connected Android transfer/device test is still desirable
for platform-specific MediaStore truncation and redirect behavior.

## Page-generated blob downloads

A WebView JavaScript evaluation callback does not await a Promise. The previous blob
saver returned a Promise from an async function and tried to decode the callback as a
data URL, so page-generated downloads failed before creating a file. Blob downloads
now keep the async result in the source page and read it in 64 KiB chunks. File writes
run on a worker; the page's state is removed when the transfer finishes or fails.
Pending MediaStore entries and partial files are removed on failure, interruption, or
an idle timeout. Navigating away from the originating page interrupts the transfer.
Repeated saves create separate Downloads records. `PhormiBlobDownloadTest` exercises
multi-chunk and empty files and a revoked blob on an Android device (API 29+).

## Opening completed downloads

Completed Downloads rows offer the normal Open/Play action and a separate **Open with…**
action for Android's app chooser. The chooser receives a read-only content URI, including
for legacy `file:` downloads converted through Phormi's FileProvider; legacy DownloadManager
entries prefer its own content URI. A generic or missing MIME type can be inferred from the
saved filename instead of sticking with `application/octet-stream`. A chooser can still be
empty if no installed app handles the format; launching it is not proof that a file opened.

The media viewer plays a completed content URI directly rather than copying a whole movie
into internal cache before starting. Unsupported, damaged, missing or unreadable media gets
an error with **Open with…** and **Back to downloads**, rather than automatically closing
onto the previous screen. Images have a back button and an external-app option too. This
does not promise every codec will work: codec support depends on Android and the device, and
some providers may supply a non-seekable stream. `PhormiDownloadOpenTest` exercises URI
grants, filename-based MIME resolution, a MediaStore audio transfer, an invalid video error,
and the Downloads row; CI runs it in the API 29 device smoke suite.
