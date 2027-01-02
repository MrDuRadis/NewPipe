# WEB SABR in the Android fork

OpenAI Codex generated the migration and tests at the fork owner's request. This is
an experiment on the two personal forks. No upstream review or approval is claimed.
The extractor comes from AudricV's stream API refactor at 22be637b. The app keeps
the MediaFormat enum from TeamNewPipe/NewPipeExtractor 87dea8c under its original
name for serialized download metadata. Its license and author credits are retained.

Check out the Android fork and the extractor fork in sibling directories named
`NewPipe` and `NewPipeExtractor`. Use extractor revision
`ee212ed23e89750f1d96bbb1c870a5f77d8eddfa`. With JDK 21, the JDK 17 toolchain and
Android SDK 37 available, run these commands from `NewPipe`.

```sh
./gradlew -p sabr-integration testDebugUnitTest
./gradlew assembleContinuous lintContinuous testDebugUnitTest
./gradlew connectedCheck
```

The last command needs an emulator or device. CI checks out the same extractor
inside the Android workspace for the app jobs. The standalone build uses a sibling
checkout. Both compile the same adapter, transport and selection code.

The fork CI gives each preview its own app ID and label (for example,
**NewPipe SABR 15a1**). This allows installation alongside older debug APKs
signed with other keys. Each preview starts with its own local data and settings.
For a local build, pass `-PsabrPreview=15a1` to select this same naming scheme.

In **Settings → Video and audio** enable **Try YouTube WEB SABR**, then reopen
a video. The switch is off by default. When the video resolver selects WEB, the
quality menu shows **SABR** before the format. This indicates source selection
only. A playback test still needs to check whether the server delivers media.
A grey SABR row above MPEG-4 qualities means direct playback was selected.
It reports the failed stage for this video. A WEB player HTTP error does not
identify a particular status code or imply any SABR media request was made.
Turn the switch off and reopen the same video to compare with the direct path
on the same extractor. This does not restore the older extractor version.

When enabled for on-demand playback the internal resolvers prefer one WEB session with M4A
audio and, in video mode, supported AVC video. They preserve the app's metadata,
quality and language choices. Unsupported selections and incomplete sessions can
use the ordinary URL path before any media request. On an opening HTTP 403, the
player may switch to a separate direct source once, as described below.
Only locally confirmed expiry permits one coordinated renewal. External players
and download recovery only receive ordinary URIs. SABR downloads are out of scope.

The standalone tests run the extractor with synthetic responses and check the
catalog, track identity, requests and bytes. Android tests cover resolver selection
and separately play a short synthetic MP4 through ExoPlayer. No live YouTube
playback is established by these checks. To evaluate the hypothesis, compare the
same public video with the unchanged app on the same connection beyond the reported
cutoff. Check seeking and background playback. Record only version, time to stall,
selected format and outcome. Keep signed URLs, visitor data and tokens out of logs.

## Checking the SABR fields

See the [field inventory and observed limits](SABR_FIELDS.md) for all 331
field declarations and 47 UMP IDs in the pinned community schemas. The
request checks run only with diagnostics enabled and do not send extra POSTs.

In the compact comparison, compare `fieldMatches` with `calls`. Check
`firstFieldGapCall` and `firstFieldIssue` for problems in the serialized client,
configuration, track selection, initialization, position, mask or ranges.
The existing proof and session checks remain separate. Compare
`declaredLastSegment` and `declaredEndMs` with the last completed range.
`lastStart` and `lastCancellation` retain the most recent sampled numeric
policies. These thresholds do not control the player.

## Checking attestation on audio alone

In paired playback the first video requirement stops new requests on the
other loader. An audio ATTESTATION_BLOCKED event cannot tell us what the
service would have returned during ordinary audio-only playback.

1. With WEB SABR enabled, open SABR lab, check **Play B or C at 0.5×**
   and choose **Audio B · elapsed session time (90 s)**. This compares
   half speed against the existing b78a1 result. No recording toggle or
   Apply step is needed. The trial waits for a single background launch.
   Reopen the lab to cancel. A remains the b74 baseline at 1×.
2. From the list, use **Background** on one authorized VOD longer than two
   minutes, starting at zero. Minimizing a running video can retain a video
   source. Do not seek. The pause at 90 s of playback takes roughly three
   minutes at half speed. The speed override is temporary.
   If a requirement or error arrives, stop there. Never replay a refused POST.
3. Choose **Copy comparison** in SABR lab. The full batch is optional. Check
   mode=audio, selected=SABR, videoCalls=0, startMs near zero and moved=false.
   The probe runs in memory and pauses through the existing progress loop.
   A late or absent sample can miss the three-second pause window.

### Detecting restored positions and comparing items

The b80a1 C report had one trial. Its first player sample and final error
were both at 69,845 ms. It never entered PLAYING. The declared duration was
25,065,895 ms, while b78a1 declared 44,124,996 ms. No selected range was
committed on b80a1. The local NO_PROGRESS decision and one measured-rate
request do not establish the effect of field 35. A pre-playback reopen at
a saved position can produce these counters without a player seek event.
The original compact report cannot identify which resume path ran.

* For an armed trial, launch one YouTube VOD from the list with Background.
  The player creates a separate queue before checking for an existing player
  or a history position. Trial playback does not update watched progress.
  The selected queue entry owns the trial. A playlist transition or another
  copy of the same video cannot consume it. A late resolver from a cancelled
  or replaced selection cannot change the new trial. Auto-queue is skipped
  for the trial. Timestamp actions and ordinary sessions keep their usual
  queue selection. There is no automatic replay.
* The Android regression plays two 256 ms silent fixtures through ExoPlayer
  using the same original item with a saved position of 69,845 ms. It checks
  each opening, continuation, measured speed and the comparison across both
  trials. These short runs must remain INCOMPLETE at the 90 s checkpoint.
* Check `audioStart`. A clean run has one open at zero, no nonzero open,
  one initial request and a PLAYING event near zero. Compare `continuations`
  with `timedCalls` for B and C, and with `rateMatches` for C.
* Exclude `INVALID_RESUME`, `INVALID_REOPEN`, `INVALID_START_OR_TRACKS`
  and `NO_PLAYBACK` from timing comparisons. The UMP outcome and local
  decision remain visible. Explicit refusal still takes priority.
* Keep the same video for all trials. In the same app process, the batch
  compares the anonymous video keys of consecutive audio trials. Expect
  `videoVsPreviousAudio=SAME`. If the b78 item is unavailable, first record
  B at 1× as a new control, then B at 0.5× and C at 1× on that same item.
  Stop on refusal. The app keeps the batch in memory until cleared or closed.

### Separating elapsed time, media position and playback rate

On b78a1 at 1×, calls 2 through 10 carried the elapsed time. The first
call past 60 s (call 8 at 60,074 ms) requested position 54,894 ms after
segment 7. Calls 8 to 10 changed the cookie each time and returned pending
without media. The loader stopped at its local limit. The declared 4,420
segments and 44,124,996 ms rule out the advertised end of the item.
The delivered bytes and final player position matched b73a1 and b74a1.

* Compare `firstAfter60` with `firstPendingGap` in the compact report.
  Both describe the POST and its response. `advanced=true` means that the
  selected range was committed on that call. Look for measuredSpeed=0.5,
  no speed change, no seek and no pause before the gap.
* If media still arrives after a minute and the gap stays near segment 7,
  the elapsed threshold alone cannot explain this stop. An earlier segment
  stalling on the first request after a minute supports a time dependency.
  Neither outcome identifies a particular attestation failure.
* b83a1 on API 37 provided valid B trials at 1× and 0.5× and a C trial
  at 0.5×. All three stopped receiving media at call 8 after segment 7.
  They delivered exactly 1,162,296 bytes through position 69,892 ms.
  The first gap occurred at 60,261, 115,061 and 114,949 ms of elapsed
  session time, respectively. All nine C continuations carried the
  measured rate of 0.5. This eliminates a strict 60 s elapsed cutoff and
  reporting the measured rate alone as sufficient explanations or fixes
  for these observations. The same segment, request count and byte count
  remain correlated. The actual server decision is unknown.
* The early C at 1× closed before its first continuation. A separate
  detailed C trace recorded an initial server-requested 4,800 ms wait.
  The shorter log cannot identify why its capture ended or the wait it
  received. The new `closedBy` and `openingDelayMs` fields distinguish
  capture closure from a mature playback failure. General collection
  settings now leave an active one-shot trial intact. Explicit Clear
  still clears it. The measured trial speed excludes post-error resets.
* These observations do not establish native stream attestation support.
  No further timing variant is requested on this evidence. Stop on
  explicit refusal and preserve existing terminal handling. A stalled
  pending response has its own user-facing error and is not retryable.
  The transport and server response handling are unchanged.

### Earlier controls

On b73a1, the last selected audio ended at 69.892 s. The player received
two consecutive policies without media at 54.896 and 64.918 s. Both
reported pending protection. The ordinary one-wait limit stopped the
loader and playback exhausted the buffer at 69.845 s. All nine request
bodies passed local proof and write checks. The server never confirmed
or explicitly required attestation on this trace.

On b74a1, the late request was sent at 67.900 s with 1.992 s left in
the selected range. Calls 8, 9 and 10 had the same control types and
lengths, with pending protection and no media. The 1,185,174 delivered
bytes and the final playback position of 69.845 s matched b73a1. This
rules out the tested timing adjustment as a sufficient fix for that case.

Trial B adds only the optional [ClientAbrState field 36](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/client_abr_state.proto)
on continuations for the activated audio trial. It reports monotonic
milliseconds since the opening request, including waits and pauses.
Field 28 still reports the measured media position. The initial request
stays identical to A because source activation can follow its dispatch.
A seek, reset or detachment disables this option. Normal playback and
paired playback keep the same request format. The existing proof, route,
transport, retry limits and response handling are unchanged across trials.

For the b74a1 sequence, expect trial=B_ELAPSED, timedCalls=9,
firstTimedCall=2 and lastAbrElapsedMs near 73343. A uses A_BASELINE
and timedCalls=0. Compare firstTargetMs, lastTargetMs, pendingGaps,
protectionState, pendingToConfirmedCall and lastMediaEndMs. Changes to
readahead alone do not demonstrate acceptance. Use the same item from zero
and check proofOrigin and the initial proof age when comparing trials.

The request audit compares the serialized playback cookie and sent or
withheld contexts against this loader's session state. cookieMatches counts
matching nonempty cookies. emptyCookieMatches counts an explicitly present
zero-length cookie carried forward. The b78a1 equivalent is eight nonempty
matches and one empty match, with nine contextMatches. The first request
normally has neither. firstStateGapCall flags the first mismatch or failed
inspection, including elapsed time and playback rate. Zero means no discrepancy observed.
sameCookieAtGap and changedCookieAtGap compare consecutive opaque cookies
at the policy gaps. Neither the cookie, the context bytes nor their hashes
are logged. Local equality and completed writes cannot establish server
acceptance. This observation does not add requests.

Only the armed audio test can schedule one extra request after two clean,
control-only pending responses. Each needs a single usable policy with
a cookie. The player must advance another 2–5 s, respect the minimum
buffer and interval, and still have at least 1 s buffered at dispatch.
The target for that trace is 67.892 s, leaving about 2 s. The next request
keeps the existing range and uses the latest policy and actual playhead.
A seek, exhausted reserve, cancellation or explicit refusal stops the
experiment. An empty late reply cannot trigger another request.

Compare lateTargetMs, lateCall (zero if unsent), latePositionMs, lateUmp,
lateProtection and lateMediaEndMs in the audioProbe line. A new complete
segment with PENDING shows delivery only. PENDING_NO_MEDIA records a gap
without explicit refusal. The outcome of this one request remains visible
after subsequent responses and after player teardown.

An audio ATTESTATION_REQUIRED is a real requirement on the audio-only path.
It shows that a second loader is unnecessary for that outcome. Reaching
90 s without confirmation remains PROTECTION_UNCONFIRMED. AUDIO_CONFIRMED
requires explicit confirmation, selected audio through 90 s and advancing
decoder output around the checkpoint. It cannot certify paired playback.
DIRECT, INCOMPLETE, INVALID_START_OR_TRACKS and OUTPUT_UNVERIFIED are not
positive results. The two-track probe keeps its independent criteria.

For either playback mode the provider associates its existing streaming
proof with the extraction using only weak references. The local check
compares opaque bytes at selection and in the encoded request before send.
proofPath=MATCH records equality. bodyWrite=COMPLETE requires OkHttp's
write completion with the expected byte count. Compare proofMatches and
verifiedWrites to calls per track. firstProofGapCall is zero if no completed
call was observed with a gap. UNOBSERVED includes a missing or released
sample and is inconclusive. A size mismatch, a source or body mismatch,
and an unreadable provider value are reported separately. No proof, digest
or visitor data enters the log. This observation does not modify requests,
select another credential, trigger retries or establish server acceptance.

## Comparing several device trials

Enable WEB SABR in **Settings → Video and audio**. Open **SABR lab** there
before the first trial, or from the quality menu in the main video player.
Enable recording, choose a speed and press **Apply**. The lab can also pause
once near 30 s or 90 s of media. Resume manually. The check runs on the UI
progress loop, so pauses and one-second samples can be late. A seek past a
checkpoint by three seconds or more skips it. The lab leaves normal speed
preferences alone and does not change transport, retries or authorization.

Use one authorized VOD from the beginning with the same quality for each
trial. Compare normal speed without a pause against normal speed with the
30 s checkpoint. Wait 35 s at that checkpoint, then resume manually. Stop at
the first error or 90 s of media. Avoid resuming from history. A new source
starts another trial, including quality changes. Reattaching the same source
replaces its earlier snapshot. Compare sessionKey across exports, since rows
may move. The videoKey pseudonym is stable only in this app process.
An in-place option change or marker stays in the same trial. Starting
collection mid-playback includes the source's earlier in-memory diagnostics.
Queue preloads do not enter the batch until explicitly activated.

**Copy comparison** includes per-track summaries, selected formats, wait
and requirement positions, speed, pauses, output counters and errors.
**Save SABR batch (.txt)** in settings exports the detailed reports via the
system document picker. The 20 most recent trials are in process memory only.
Save before app termination or disabling WEB SABR. Disabling collection
stops recording but keeps the batch. Clearing it also turns collection off.
Each recorded log keeps its first 40 and latest 256 events. Check dropped
and evicted counts. The batch contains no media URLs, video IDs, proof
values or cookies. No network upload is performed by the lab.

During an explicit pause, only the local 30 s readahead cap stops counting
time. Server intervals and backoff still use elapsed time. PAUSE_WAIT_MS
measures pause time inside a completed readahead wait. The lab summary also
counts open pauses and freezes the duration at a player error. When a pending
response carries parts 52 or 53 together with a positive backoff, the same
bounded control wait applies. An explicit attestation requirement still stops
both loaders. Check BODY_FAILED and lastBodyFailure for errors during UMP
reads after HTTP headers. CALL_FAILED covers failures before headers.

## Sharing a playback log

With WEB SABR enabled, reopen the video and reproduce the problem. Tap the
quality button, then **Copy SABR log** at the bottom of the list. If the
player has already closed, use **Settings → Video and audio → Copy SABR log**
in the same process. Paste the text into a message, review it and decide
whether to send it. No upload is performed. No ADB or system log is needed.

### Reading a v4 report

The header keeps time to first frame and to first PLAYING in milliseconds
from resolution. A missing event is -1. Buffering after PLAYING includes
seeks. The first explicit requirement and first player error remain visible
even when the event window drops intermediate lines. Compare their relative
times (atMs) separately from the positions in the media.

- Match REQUEST, HTTP or CALL_FAILED, RANGE and UMP_RESPONSE by call. This
  local number increases across both tracks, reopens and renewals. The
  protocol number rn starts at zero independently on each track. lastCall
  on loader events identifies the preceding call, including during waits.
  A blocked operation has no new call.
- aheadMs is the selected range end minus the position sent. RANGE records
  a clean response containing selected timed segments. The summary retains
  the last such end per track (-1 if absent), even across opens. Compare
  lastMediaCall with subsequent seeks. A clean range may still be pending
  protection. deliveredBytes counts selected bytes at response close,
  including partial bodies and initialization. lifetimeMs includes reader
  stalls until close. Neither value measures network throughput.
- PROGRESS samples the UI loop about every five seconds and on transitions
  to playing, buffering or player error. Compare position, total buffered
  duration, speed and decoder output counts between samples. A missing
  decoder is -1. Counters may reset when a decoder is replaced and are
  not totals for the item. A seek or a paused player changes interpretation.
  Logs stay in memory and exporting still requires a manual copy.

For a timing comparison use the same authorized VOD from zero twice, at
1.0x and 0.75x, with the same device, connection, client and formats. Avoid
seeks, pauses and quality changes. Stop each observation at the first
failure or 90 s of media. Compare firstRequirement atMs relative to first
PLAYING, requestPositionMs, range ends and decoder progress. If a requirement
arrives before PLAYING, use the resolution clock. Keep each run separate.
Do not retry a refused request. A timing correlation cannot identify the
required proof.

The report includes a per-extraction WEB report, even when the player starts on a
direct stream. The relative event clock starts at resolution. The extractor
line carries earlier durations in milliseconds and can come from cached
stream information. `webMs` covers the optional WEB metadata path including
provider and player context. `prepareMs` covers the player manager call.
A duration of -1 indicates a stage that did not run.

- `NOT_RUN` means the WEB media URL preparation stage was never reached.
- `NOT_NEEDED` and `PREPARED` indicate an unchanged ordinary endpoint and
  an accepted player result respectively.
- `PLAYER_IO` means the manager reported an I/O cause.
- `PLAYER_SOURCE` identifies failure to obtain the player code;
  `PLAYER_FUNCTION_EXTRACTION` identifies failure to locate, extract or build
  the helper; `PLAYER_FUNCTION_EXECUTION` identifies failure while running it.
  `PLAYER_ERROR` remains a generic fallback. No exception message or URL is
  copied. The isolated player helper test uses a synthetic object only and
  does not establish that a current live player is compatible.
- `NO_RESULT`, `INVALID_RESULT`, `INVALID_INPUT`, `UNCHANGED`,
  `DESTINATION_CHANGED` and `QUERY_CHANGED` describe local rejection of
  the result. No rejected endpoint is sent to the media server.

Request totals count SABR media calls only. `DIRECT_OPTIONS` and
`DIRECT_RESOLVE` also appear on an initial direct selection. `ATTACHED`
records the state observed when player metadata became available. Check
`PLAYING` and `NOT_PLAYING` independently of a first frame or a ready state.
The quality menu snapshot includes buffered duration, play intent, actual
playback and loading. Copying from settings uses the last recorded events.

Each track logs its format number, media position and last segment when
requesting data. `headersMs` measures the wait for response headers, including
connection setup. `type` is a fixed category. `declaredBytes=-1` means no
known length. `TRACK_BYTES` counts media bytes returned to the player for a
response when it closes. A `UMP_RESPONSE` entry records a fixed parser
outcome, the number of part headers, their declared payload lengths, selected
media bytes, selected/other format header counts and completed selected
segments. `partSample` contains up to 16 numeric part type:length pairs;
`itagSample` contains up to eight numeric format identifiers. These are framing
metadata, not payload bytes. `EMPTY` indicates immediate EOF;
`NO_SELECTED_HEADER` indicates a response without a selected media header;
`MISSING_END` indicates a selected track without a complete segment at EOF.
`TRUNCATED`, `IO_ERROR` and `INTERRUPTED_IO` retain the failure category only.
A response closed before reaching EOF can have outcome `OPEN`.
Error bodies are never read for diagnostics.
`CALL_FAILED` records a bounded cause category and the last OkHttp phase.
`connectStarted` and `acquired` indicate observed connection events.
`bodySent` records local request body completion, not server acceptance.
A zero millisecond wait is a rounded-down duration. No exception messages,
addresses, or headers are recorded. The proof age measures time since local
generation and says nothing about the age of the socket.

Each open has a private connection pool. Sequential requests can reuse a
connection for the same track. Closing the source evicts its idle sockets.
A transport failure never triggers a replay of the POST.
After a startup 403, look for direct track counts, `DIRECT_FALLBACK`,
`DIRECT_RESOLVE` and a subsequent first frame. A first frame on the direct
source does not demonstrate SABR delivery.

The log retains the first 40 events and the latest 76 events in memory.
An omission marker separates them if the log overflowed. A preloaded item has its own
log. Turning off WEB SABR invalidates previous reports. Closing the process
loses them. Clipboard copies are independent. The report excludes video IDs,
titles, URLs, credentials, raw exceptions, payloads and wall-clock timestamps.

## Reading WEB playback status

In build 16a1, `NOT_PLAYABLE` included every missing or non-OK WEB player
status. That log cannot be decoded into a specific rejection retroactively.
Newer reports distinguish missing and unknown status, login or content checks,
offline streams, player errors and explicit unplayability. A small set of
known English reason phrases can refine the category. Unrecognized or
localized messages retain the general status. No server text is copied.

`selected=direct` means the subsequent player events describe the ordinary
URL source. A ready state or first frame on that source says nothing about
SABR media delivery. A short report cannot rule out a later failure.

## Full WEB playback context

Build 17a1 received two UNPLAYABLE results. The full WEB request now
includes the current video watch URL and the player timestamp from the
existing NewPipe player manager, following the full WEB client at
[09524311](https://github.com/TeamNewPipe/NewPipeExtractor/blob/0952431121f49a97c3ad289971e12ccf44410501/extractor/src/main/java/org/schabi/newpipe/extractor/services/youtube/YoutubeStreamHelper.java).
A cold player cache can require additional downloads of public player
metadata. If the timestamp is unavailable, NO_PLAYER_CONTEXT identifies that
stage and ordinary streams remain usable. A denied WEB response is never
retried. With the preference off, the optional provider returns no session
without calling the token generator. Toggling it clears YouTube stream
entries in the in-memory info cache. Reopen the video to resolve a new source.

To compare, use the same video and connection as the previous build.
Check both the extraction outcome and the selected source. If SABR was
selected, check media HTTP events, first bytes, a rendered frame and
playback beyond the previous interruption. The request change alone does
not demonstrate that YouTube will offer the stream.

## Recovering from a denied initial media request

A 20a1 device report reached the SABR media endpoint and received HTTP 403
during open. The generic I/O handler could have reselected the denied source.
The transport now reports a typed failure. It never retries the denied POST.
Before a ready state or first frame, the player can use a separate ordinary
stream already offered for the same item. It preserves the resume position
and excludes SABR on subsequent resolutions of that queue entry. Another
entry for the same video is independent. A denial on a continuation or
after playback begins is terminal for that source.

The quality menu shows the 403 fallback. The copied report should show
`HTTP 403`, `DIRECT_FALLBACK` and `selected=direct`. A later first frame in
that report confirms ordinary playback only. A successful SABR session
requires `selected=SABR`, successful media responses and actual playback.
The opt-in setting stays unchanged and turning it off invalidates the log.

## Recovering from a response without complete UMP media

Build 25a1 received HTTP 200 and UMP content on both initial tracks but
neither returned any media bytes to the player. A clean EOF without a complete
selected track is now a typed terminal error. Before playback starts, only an
initial response with no returned media bytes may switch to a separately
available direct source, using the existing per-item recovery guard. No POST
is replayed. A continuation or a response that has already returned media
bytes cannot claim startup recovery. HTTP redirects remain disabled.
Look for the `UMP_RESPONSE`
and `sabr_media_incomplete` fallback entries; `code=200` on
`DIRECT_FALLBACK` indicates an accepted HTTP response with incomplete media,
not a denial. No live media support is inferred from this fallback.

Build 26a1 returned the same three control types on both tracks:
57 (SABR_CONTEXT_UPDATE), 67 (SNACKBAR_MESSAGE) and 35 (NEXT_REQUEST_POLICY).
The `controls` summary records up to six fixed control descriptions with
numeric fields, booleans and presence flags only. Missing integers are -1;
missing booleans are absent. An opaque context value, playback cookie, video
identifier, or unknown field is never included. Malformed ignored controls
are recorded as INVALID_METADATA without changing playback behavior.
Context exchange is handled separately by the session. Diagnostics never
replay requests or infer the meaning of the snackbar identifier.


## Honoring a server control wait

Build 27a1 received HTTP 200 on both tracks with no media, a context
update and a request policy specifying a 4800 ms delay. A clean
control-only response with an explicit positive backoff is now classified
as `CONTROL_WAIT`, not incomplete media. The next exchange uses the same
session after the full server delay. The delay is cancellable; at most
three consecutive control waits and 30 seconds in total are allowed
without completed media. Session context values and cookies remain
opaque, are sent only as directed, and are never logged. Part 59 can start,
stop or discard previously issued types in this open. Unsupported context
scopes, write policies or sending policies stop the source with
`CONTROL_ERROR`. No media progress or access permission is fabricated.
A successful session still requires actual media and player progress.
The implementation does not render ads or implement ad playback;
server requirements it cannot support remain terminal.


## Diagnosing protection status

Build 28a1 confirmed the 4800 ms control wait, then received HTTP 200
with UMP parts 47 (PLAYBACK_START_POLICY) and 58 (STREAM_PROTECTION_STATUS).
The report now contains a diagnostic-only `PLAYBACK_START` summary and an
independent `protection=STREAM_PROTECTION(status=... maxRetries=...)` field.
The latter is retained even if the bounded ordinary control sample fills.
No video identifier, token or opaque policy bytes are logged.
`PROTECTION_UNCONFIRMED` identifies a terminal unconfirmed or malformed
protection record. Status 1 denotes confirmation; status 2 is a distinct
pending state. A pending state can accompany media provisionally supplied
by the server; such media must still pass every format and segment check.
A completed pending response is identified as `COMPLETE_PENDING`.
An explicit positive server backoff (`PROTECTION_PENDING_WAIT`) remains
subject to the existing wait budget. A separate case applies mid-playback
when a clean response supplies a new request policy and no selected media.
See the b53a1 observation below. Other pending responses without complete
media or a wait are terminal (`PROTECTION_PENDING_NO_COMPLETE_MEDIA`).
A pending state survives response
boundaries and cannot renew expired credentials. Status 3, unknown,
duplicate or malformed statuses stop immediately without automatic retry,
session renewal or direct-source recovery. No proof is fabricated and no
status is rewritten. A 200 response alone is not proof of authorized media.


## Device validation: attestation boundary

A build 30a1 Android 17 / API 37 report verified native SABR playback without
direct fallback. After the server's 4800 ms initial wait, both tracks
returned complete media under status 2. First frame and playing occurred
at approximately 5.44 s and 5.57 s from resolution. The video response
then reached a confirmed segment boundary at 62095 ms. On request 5,
the server sent status 3 with maxRetries=10 instead of media. Playback
stopped at 61996 ms after buffered data drained.

This validates the transport and parser for the observed provisional
session, not durable stream attestation. Status 3 is now explicitly
reported as `ATTESTATION_REQUIRED`, distinct from a malformed status;
the user-facing error recommends the supported YouTube player/browser.
No additional POST, credential renewal, or alternate track fallback
is triggered for the affected track by that requirement. The numeric retry count is
diagnostic only: it is not permission to retry without valid attestation.
A supported way to satisfy the requirement with this native source is
still outstanding. Keep WEB SABR experimental until long playback under
confirmed protection is validated.


## WEB delivery headers

The WEB extractor attaches origin and referrer metadata to the SABR
`HttpDeliverySource`. The Android adapter used to drop this pair when
translating the manifest to an OkHttp request. This is separate from the
watch-page referrer on the initial player request.

Only the extractor's two single-valued public WEB root headers are eligible.
An incomplete, duplicated or non-root pair is omitted. No caller headers,
authorization values, cookies or watch URLs are copied. The pair stays with
the manifest across loader creation and validated UMP redirects. The active
source supplies its own pair after renewal. HTTP redirects stay disabled.
`webDeliveryHeaders=true` records that OkHttp finished sending headers with
both names present. It contains no header values and says nothing about
server acceptance.

The offline extractor and transport test checks the pair on all three
requests, the unchanged proof bytes and a terminal status 3. This corrects
an adapter discrepancy. It does not provide a new attestation mechanism.
The effect on the b58a1 one-minute boundary is unknown.

## Proof propagation regression

The cross-fork test now uses deliberately distinct synthetic player and
streaming proofs and follows the actual extractor manifest through a
server-directed control wait, a complete provisional response and a
terminal attestation requirement. It decodes the captured synthetic
protobuf bodies independently of the request encoder to check that the
provider-issued streaming proof is unchanged across continuation requests,
the player-request proof stays in its intended request, and the cookie and
opaque session context are preserved. An extra request after status 3
fails the fixture. The test does not generate, authenticate or replay real
proofs, and cannot determine whether a live server accepts a proof.
The owner chose to retain the native SABR player; an embedded official
player is not within the scope of this experiment.


### Preview 33: provider lifetime observations (diagnostic only)

The optional metadata follows the exact ordinary WEB streaming-URL proof from the
provider result to its extracted manifest and each selected track, including any
independent permitted URL renewal. It is not proof of native SABR attestation.
The copied SABR report appends `proofOrigin` (FRESH, REUSED, RECOVERED or UNKNOWN),
`proofAgeMs` (monotonic age since streaming-proof generation), and
`proofLocalRemainingMs` (signed time to the provider's existing local safety-margin
deadline, or null if unknown) to request and UMP response lines. The field
`proofKind=WEB_STREAMING_URL` labels provenance, not accepted server scope.
The existing extraction status covers unavailable or failed provider generation.
No raw token, identifier, cookie, or response payload is included by these new
observations. The observations are transient and do not affect serialization of
requests, manifest equality, renewal, or the terminal required state. Existing
provider debug statements that printed raw proofs, identifiers and challenge
results have been replaced with fixed messages.

For this test use authorized long-form content, let the native source play until
it stops or has played for at least ten minutes, then copy the bounded SABR log.
Do not reset or retry a session in response to an explicit attestation requirement.
If the required status arrives with a recently generated proof and substantial
local lifetime remaining, its local expiry is not a sufficient explanation.
This still does not establish server acceptance or a supported native proof scope.
The cross-fork offline test uses synthetic provider observations and checks that
they survive extraction and are associated with the terminal response without a
further POST. The tested proof remains unchanged.


### Preview 36: read-only WebView Media Integrity capability

The existing proof-generation WebView records the result of the public
`WEBVIEW_MEDIA_INTEGRITY_API_STATUS` feature check and, if available, the
configuration exposed by `WebSettingsCompat.getWebViewMediaIntegrityApiStatus`.
The probe runs once at construction on the main thread. It neither changes
settings nor requests an attestation; WebView network settings and proof
generation are untouched. It records no app identity, provider token, origin
rule, or response payload. The snapshot follows the existing manifest-bound
diagnostics and is appended as `webViewIntegrityConfig` on request and UMP
response lines. Meanings:

- `UNSUPPORTED`: feature check returned false;
- `QUERY_FAILED`: configuration could not be read;
- `NOT_MEASURED`: provider does not supply the observation;
- `ORIGIN_OVERRIDES_PRESENT`: rules exist, no effective origin decision inferred;
- `DEFAULT_ENABLED`, `DEFAULT_WITHOUT_APP_IDENTITY`, `DEFAULT_DISABLED` or
  `DEFAULT_OTHER`: default configuration in the absence of overrides.

Even `DEFAULT_ENABLED` is not a token, a native SABR capability, or acceptance
by the server. An ordinary streaming URL proof remains distinct from native
attestation. The synthetic cross-fork regression now associates this category
with the correct manifest and confirms that a terminal required response
still stops delivery, with the same serialized streaming proof and no further
POST. The Java and Kotlin tests separately exercise metadata defaults,
classification and unknown states.

**Conditional future native contract.** The documented Android WebView
[configuration API](https://developer.android.com/reference/androidx/webkit/WebViewMediaIntegrityApiStatusConfig)
controls embedded-origin permissions; the
[official YouTube player](https://developers.google.com/youtube/iframe_api_reference#Android_WebView_Media_Integrity_API_integration)
handles its own attestation. No supported native raw-SABR attestation operation
has been identified. A future `SabrAttestationProvider` must be separate from
the ordinary PO provider and must have an explicitly supported verification
contract with the media service (native client identity, proof scope and
server-defined exchange, acceptance, rejection and expiration). No live
attestation stub is added in this preview. The current mock transport is the
controlled test surface for the protection boundary; tests must not imply a
real attestation or transfer credentials from an embedded player.

For the next diagnostic, use an authorized test item and copy the app's SABR
report after the first outcome. Stop on the required state. This preview
only measures configuration and is not expected to fix the cutoff. If
`DEFAULT_ENABLED` is observed, it does not establish that the native source
can obtain an accepted proof. Do not repeatedly retest the same denied
session or generate new previews without a concrete supported capability.

## Measuring native stream confirmation

Each track summary retains observations from UMP part 58 even if the detailed
events have rolled out of the log. This is diagnostic only. The reader, request
body, provider and retry policy keep their existing playback behavior.

| Field | Interpretation |
| --- | --- |
| `protectionState` | `UNSEEN` until an explicit status. The fork maps 2 to `PENDING`, 1 to `CONFIRMED`, 3 to `REQUIRED` and malformed or unsupported status to `INVALID`. |
| `firstPendingCall`, `firstConfirmedCall` | First source-wide call number for each observation in the current track session. Zero means absent. |
| `pendingToConfirmedCall` | First explicit 2 to 1 transition, including two parts in one response. Zero also occurs for an immediate confirmation. |
| `confirmedThroughMs` | End of the last clean selected media range observed while confirmed, or -1 without such a range. This cannot establish the status of earlier bytes. |

The [message schema](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/stream_protection_status.proto)
only names a status and retry count. It gives no reason for a refusal.
An omitted part carries forward the last observation within that track
session. A new request sequence clears old confirmation. Status 3 remains
terminal for the source. A local block of the sibling loader leaves its own
observed status intact. No attestation conclusion is inferred from a WebView
setting, local proof lifetime, HTTP 200 or the amount of media delivered.

The offline transport test supplies the same 125 s of media with either one
or both tracks confirmed. The simulated probe criterion must distinguish
these cases. Independent Android playback tests exercise confirmed and
refused responses on real loaders. Only the live probe measures a service
response. The positive criterion below is a conservative test of this fork,
not an assertion that YouTube documents a two-track confirmation protocol.

## Native attestation: source-level refusal

The public WebView Media Integrity API is scoped to the embedded media
provider. AndroidX configures origin permissions, not a native SABR proof.
The ordinary Play Integrity token is verified by the app's linked project;
its WebView-specific request mode is explicitly restricted to allowlisted
system callers (see [Android's builder reference](https://developer.android.com/google/play/integrity/reference/com/google/android/play/core/integrity/StandardIntegrityManager.PrepareIntegrityTokenRequest.Builder)).
No supported native YouTube SABR attestation exchange has been identified.
Do not configure restricted modes or reuse embedded credentials.

The local terminal protection requirement now belongs to the logical
SABR media source and is shared by its audio and video loaders. Status 3
observed on either track prevents new exchanges, including a new loader,
a seek requiring a new exchange, or an expired-session renewal in that
source. It is not cleared on loader close. An already admitted HTTP
response can finish supplying media actually offered by the server; a
replacement obtained during a concurrent refusal is not used. Pending
and accepted statuses remain per-track and do not clear a required state.
Unrelated sources do not share the gate. This is a conservative local
policy, not a claim about the scope of the server's attestation challenge.
`ATTESTATION_BLOCKED` reports a locally prevented exchange; no real
credential or new attestation mechanism is introduced. Synthetic tests
exercise sibling continuation, reopening, seeking and expiry/late refresh.
The service requirements for continued playback remain unverified.

### b58a1 terminal transition on Android 17

Video had 60,000 ms of selected media. At position 45,001 ms its response
carried only the other track. The scheduled request at 55,029 ms returned
HTTP 200 with a type 58 status of 3 and no media. Audio was already waiting
for position 64,892 ms. The local gate prevented its next exchange. The player
reported an error at 59,914 ms. This result rules out the tested pacing change
as a sufficient fix. It does not identify which proof the server expects.

The initiating loader logs `ATTESTATION_REQUIRED` with its zero-based request
number, the position sent at request time (or -1 without a playhead), and the
last committed segment boundary. The terminal response clears the old
`protectionPending` flag. Only the explicit status 3 sets the gate. A sibling
reports `ATTESTATION_BLOCKED` when it observes the gate, including while
waiting for an explicit backoff. Neither event authorizes a retry.

The offline regression uses synthetic segments and the observed timeline to
check both policy waits and explicit backoff. The expected result is a typed
terminal failure and no further POST. Passing that test does not demonstrate
that native attestation is available or that online playback continues.

### WEB provider lifecycle (Android JVM tests)

`WebProofSessionCacheTest` uses synthetic generators in the app JVM suite.
A session becomes visible only after initialization succeeds. Readers keep
their own generator alive through concurrent replacement. A late failure
cannot evict a newer session. The one local recovery for a lost cached
WebView is independent of UMP responses and never runs on a server refusal.
No proof format, SABR request or choice of transport changes here.

The b36a1 device trace records a fresh session with local time remaining
when the video request at 62,095 ms of buffered content returns status 3.
It does not demonstrate a cache failure. Passing these tests cannot verify
server acceptance. A device run would need to show further complete SABR
media on both tracks and playback beyond the previous boundary.

### Reproducing the device boundary without network access

The Android transport suite models the four provisional batches ending at
18,051, 36,569, 57,090 and 62,095 ms. It uses synthetic media bytes and a
shortened initial delay. In the refusal case, request 5 ends with status 3
and no more requests. In the confirmation case the fixture supplies status
1 and three more segments through 92,095 ms. This checks how a native loader
responds to different server outcomes at the same position. It cannot
establish which outcome the live service will return.

A socket timeout during pending protection stays distinguishable from
an explicit status 3. Neither should trigger a generic player reload.
A sibling that encounters a network failure after a known refusal retains
the source's terminal decision. Ordinary timeouts outside these states and
explicit loader cancellation keep their original error types.

### Playback position and delivery cadence

The loader previously used the last downloaded segment's end as the player's
position. In the 36a1 report the video buffer reached 62,095 ms just over
six seconds after playback began. The actual position was not sampled at
that request. The [public client state schema](https://github.com/LuanRT/googlevideo/blob/main/protos/video_streaming/client_abr_state.proto)
describes player time separately from the buffered ranges.

A source-local clock now observes ExoPlayer's period position on the playback
thread. Audio and video read the same clock, including after pauses and seeks.
The requested start is used on open and when no valid sample is available.
Completed segment ranges retain their own timestamps. For each completed
media response with a valid track-specific read-ahead target and maximum
request interval, the loader waits for playback to catch up. This wait is
interruptible and capped by the remaining interval and a local 30 s bound.
Explicit server backoff is preserved. Neither approval nor rejection is
inferred from timing.

For a device test, enable WEB SABR in this preview and play the same VOD for
at least two minutes without seeking. Compare `playerTimeMs`, `endMs`,
`targetMs` and `READAHEAD_WAIT_MS` in Copy SABR log. Check for complete media
on both tracks beyond the old boundary, actual player progress, and no
direct fallback. A later refusal at the same media boundary is still a failure.

### Paired track selection and actual buffered ranges

On b54a1, video requests 9 and 10 for itag 298 returned three headers for 251
each while the player was consuming audio 140. Both loaders reached their
one-wait limit. The playback error occurred at 60.155 s. This does not identify
the server's reason for withholding further segments.

In paired playback, both POSTs now describe the selected audio and video
([request fields 16 and 17](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/video_playback_abr_request.proto)).
The track mask still requests only one track per loader. The other format
appears in initialized formats and buffered ranges only after its loader has
read a complete response with selected segments for the same open position
and the reported playhead is inside the range. Each loader retains its own
policy, cookie, route and contexts. Audio-only playback is unchanged.

Check `peerItag`, `peerEndMs` and `peerLastSegment` on REQUEST lines. A zero
peer end means no companion range was advertised. Compare unwanted 251
headers, selected 298 and 140 segment progress and actual playback beyond
90 s. Fewer unwanted bytes alone do not establish continuous playback.

### No selected media near the readahead target

On b53a1 the video request had 14,998 ms buffered and received only itag
251. Audio had 14,971 ms and received controls alone. Both had status 2
and a 15 s target. Neither response supplied a selected segment. The log
does not establish why the server omitted those segments.

`POLICY_WAIT` tests whether a subsequent scheduled request can continue.
It requires prior playback progress, a single pending status, clean EOF,
no unfinished tracks or unknown parts, one fresh policy with cookie,
a positive track target and maximum interval, and at least half the target
and 2 s buffered.

On b56a1 video 136 and audio 140 both received controls again after 2 s
of progress. Playback stopped at 60.728 s. The new experiment schedules the
same single continuation later, keeping a reserve of one third of the target,
at least 2 s and any larger per-track minimum (policy fields 5 and 6).
The advance is capped at 10 s and reduced for short request intervals.
If there is too little room for progress, the response is terminal.
`POLICY_RESUME_AT_MS` logs the planned media position, not a wall-clock delay.
For the observed 15 s targets, the planned positions are 55.875 s for
video and 64.892 s for audio if playback reaches those positions.
A pause does not count. The existing deadline caps the wait at 30 s. `POLICY_STALLED`
ends the load if progress is insufficient. The next request retains the
completed range and reports a new measured playhead. In ordinary playback, a second
such gap before selected media progress is terminal. See the opt-in
audio-only experiment above for its one additional observation. No session restart, direct
fallback, proof change or retry on refusal is involved.

### Coordinating the two progressive loaders

After preparation ExoPlayer can leave a track paused when it starts slightly
ahead of the other track. The other loader can then wait for playback to
advance while the player waits for the paused track. Each SABR loading
request wakes every unfinished child once. ExoPlayer still controls when to
request loading and reports the minimum buffered position. Each track keeps
its own server backoff and read-ahead target.

### Real-time offline Android regression

Two Android tests use the same local silent AAC and black H.264 fragments,
with sequential decode timestamps and 23 batches of 4,096 ms per track.
Both start with pending protection, a 15 s target and a validated UMP
redirect on the video track. The interceptor checks the host, request
number, track mask, selected formats and completed range on each POST.

At 61.440 s buffered, video receives only an audio segment. Audio receives
only controls after buffering 69.632 s. These boundaries approximate the
b60a1 trace using whole local batches. The next video request is due with
5 s of video remaining. The two tests differ in the server response.

- `playsBothTracksPastOneMinuteWithoutRebuffering` supplies confirmed
  media, requires both tracks, 24 requests per track and natural completion
  at 94.208 s without rebuffering.
- `reportsAttestationAtVideoBoundaryWithoutRetryOrFallback` returns HTTP
  200 with status 3 and a retry count of 10. The player must report the
  typed failure near the end of buffered video. The waiting audio loader
  must observe the requirement locally. No later POST is allowed.

Both cases exercise real ExoPlayer loaders at normal speed. Neither test
contacts YouTube, generates a proof or establishes service acceptance.

### UMP routing

A response may include [SabrRedirect](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_redirect.proto)
(part 43) alongside format metadata (42) or media. The reader keeps
validating metadata and consuming media until EOF. All open segments must
have an end marker. If playback needs more data, the next numbered request
uses the validated HTTPS Googlevideo playback URL for that track. Completed
ranges, session state, backoff, protection state and original expiry still
apply. The route resets on close or renewal. Repeated routes, more than
three hops and invalid destinations are terminal. Look for `outcome=REDIRECT`
or `REDIRECT_REJECTED` with a fixed `redirectReason` in the log. URLs are
never logged.

### Manual YouTube playback check

The fork's **CI** workflow runs a short local preflight on its own SABR PR.
It runs after the API 35 tests on the same standard Android emulator.
The live job uses a separate Google APIs emulator. Ordinary test discovery
skips the dedicated probe. Pull requests cannot select live mode.
The **SABR integration** workflow stays offline.

Only run a live check where automated access is permitted under the
[YouTube terms](https://www.youtube.com/static?template=terms) and the video
is authorized for this test. Use a public, unrestricted, silent test VOD with
an audio track, a video track and at least 120 seconds of content. The input
is public workflow metadata. Never supply a private link, account or cookie.

In **Actions → CI → Run workflow**, select `experiment/sabr-android` and
supply just the 11-character video ID in `sabr_live_video_id`. If the UI
does not show the branch input, use the GitHub CLI from an authorized account.

```sh
gh workflow run ci.yml --repo MrDuRadis/NewPipe --ref experiment/sabr-android \
  -f sabr_live_video_id="$AUTHORIZED_TEST_VIDEO_ID"
```

A live dispatch selects only the YouTube job. It uses the app's registered
provider and WEB resolver, with no account, direct fallback or automatic
second attempt. A pass requires 121 seconds of playback for VODs of 125 s
or longer, or 90 s for existing 120–124 s fixtures. It requires no return
to buffering after READY, both tracks selected and new decoded audio and
video output in the final two seconds. Each track must explicitly report
confirmation and commit media reaching the target while confirmed.
The probe accepts direct confirmation as well as a pending-to-confirmed
transition. A partial confirmation or an entirely pending session yields
`PROTECTION_UNCONFIRMED` even with sufficient decoded playback.
Both modes use standard player startup settings.
The four-second offline preflight uses a 64×64 surface and 12.288 s of
local media, below the 15 s pacing target. The separate long playback tests
cover paced loading. An offline PASS cannot certify YouTube.

The runner exports the verdict, playback and target positions, and the two
categorical protection states. To test its output validation without a device,
run `python3 sabr-integration/test_playback_probe.py`.

`EXTRACTION_*` classifies failures before source selection by exception type
(including DNS, TLS, timeout, HTTP, parsing, verification or availability)
without inspecting potentially sensitive messages. Parsing and availability
errors include `_BEFORE_WEB` or `_WEB_<status>` when the extractor has timing
diagnostics. This reports the last known WEB state from the same attempt.
It does not identify which field failed to parse. `EXTRACTION_FAILED` is
the unknown case. `NO_SABR_*` covers unsuitable sources or WEB statuses.
`HTTP_403` and `ATTESTATION_REQUIRED` are distinct from transport errors,
`REBUFFERED` and `TRACK_STALLED`. Missing or skipped results fail the job.
A hosted runner's network, WebView and emulator differ from a physical
phone. A failure identifies this run's observed symptom only.
