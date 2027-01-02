# WEB SABR field audit for the Android VOD loader

The baseline is [the b76 loader](https://github.com/MrDuRadis/NewPipe/tree/c86f25dae172ff0213e85fc5b9bd235f0e0bd7fd/app/src/main/java/org/schabi/newpipe/player/datasource/sabr).
The tables describe this revision, including the fixes below. They cover the 41
[video_streaming schemas](https://github.com/LuanRT/googlevideo/tree/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming)
and [misc/common.proto](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto) from googlevideo
at `407a418cf23d2a17fb82d32ca3b04a8bc0521bb0`. These are community definitions. The service can
use other fields or require conditions absent from this snapshot.

## Findings

* All five fields marked required occur on BufferedRange. Both loaders send all
  five for each published range, plus TimeRange. The audit found no wrong tag
  or wire type among the fields emitted by this VOD writer. This covers seven
  of 16 root field definitions across modes and two of 50 ClientAbrState fields
  in normal playback. B adds elapsed time on eligible audio continuations.
  C also supplies the measured playback rate when a sample is available.
* The [reference stream](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/src/core/SabrStream.ts#L343) and
  [reference adapter](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/src/core/SabrStreamingAdapter.ts#L352)
  send different optional state. The stream includes elapsed time from the outset.
  The adapter uses playback rate, viewport flexibility, bandwidth estimate,
  visibility and other state. ClientAbrState 35 is a float. Part 35 is an
  unrelated policy. No reliable mapping from the available metadata to
  authorization or license fields was identified. The fork leaves them absent.
* The extraction boundary is [SabrExtractorAdapter](../app/src/main/java/org/schabi/newpipe/player/datasource/sabr/SabrExtractorAdapter.java).
  It takes the POST URL, expiry and delivery headers separately, validates
  WEB client 1 and track membership, and decodes the configuration and
  streaming proof. The extractor is pinned to
  [ee212ed2](https://github.com/MrDuRadis/NewPipeExtractor/tree/ee212ed23e89750f1d96bbb1c870a5f77d8eddfa).
  Sharing a manifest does not merge the two loaders' cookies or contexts.
* Header 20 previously let ticks override explicit zero milliseconds in one
  field order. The new reader uses presence, floors missing start and rounds
  missing duration up with overflow checks. A zero media duration is invalid.
* Part 59 previously always stopped the session. Packed and unpacked start,
  stop and discard lists now operate on existing context types. Unknown,
  repeated, empty or malformed instructions fail before mutation. The fork
  is stricter than the [reference implementation](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/src/core/SabrStream.ts#L755)
  for unknown types and scopes. A policy alone never grants another POST.
* Parts 47 and 53 now expose numeric thresholds in the compact summary.
  These do not change ExoPlayer startup or cancellation behavior. Part 52
  reports field presence only. Part 42 exposes the declared end and last
  segment separately from the received range. Terminal controls stay terminal.

## Reading an audio comparison

The b74a1 audio trace reached segment 7 and 69,892 ms. Calls 8 to 10 returned
parts 47, 58, 52, 53 and 35 with zero selected media. Status 2 persisted,
the final request had 1,992 ms ahead, and the local wait limit ended the
loader. Playback exhausted the buffer at 69,845 ms as on b73a1. The trace
contains no part 59 or status 3. Lengths cannot reveal the nested values
or prove that two cookies were identical. In b66a1 and b71a1 the video
loader actually saw status 3. The other loader then stopped locally.

In b78a1, trial B transmitted field 36 on all nine continuations. The
first gap was at 60,074 ms of session time and 54,894 ms of playback.
The three gaps carried different consecutive cookies. The final response
was terminal, so only the first two changes could be checked on the next
POST. The five-byte opening policy fits the observed 4,800 ms backoff and
a present, zero-length cookie. The reader now distinguishes `EMPTY` from
`ABSENT` and counts verified empty writes as `emptyCookieMatches`.
The cookie contents remain opaque.

* Compare `fieldMatches` against `calls`. A gap gives `firstFieldGapCall` and
  `firstFieldIssue` for the emitted state, client, config, selection,
  initialization IDs or ranges. A malformed record can produce INVALID.
  Zero gaps with fewer matches than calls leaves some calls unobserved.
* Check `firstStateGapCall` independently for the cookie, sent and withheld
  contexts, elapsed time and rate. Check `proofMatches` and `verifiedWrites`
  separately. These comparisons establish local consistency and write length.
  They cannot establish server acceptance or correctness of the source inputs.
* Compare `declaredLastSegment` and `declaredEndMs` with `lastMediaEndMs` and
  the last committed number. Missing numeric diagnostics use -1. The last
  sampled policies are `lastStart` and `lastCancellation`. The latter reports
  the lowest nonnegative minimum, without guessing the unknown item conditions.
  Only the first six ordinary controls per response enter the sample.
* The schema defines status as an integer. The fork interprets 1 as confirmed,
  2 as pending and 3 as a terminal requirement. Observe explicit transitions
  and subsequent delivered media separately. A retry count never triggers a
  credential change or a new POST.

## Code and regression checks

The [writer and header reader](../app/src/main/java/org/schabi/newpipe/player/datasource/sabr/SabrWire.java),
[session](../app/src/main/java/org/schabi/newpipe/player/datasource/sabr/SabrSession.java), [UMP reader](../app/src/main/java/org/schabi/newpipe/player/datasource/sabr/UmpTrackReader.java)
and [control diagnostics](../app/src/main/java/org/schabi/newpipe/player/datasource/sabr/UmpControlDiagnostics.java) implement the tables.
The local [field](../app/src/main/java/org/schabi/newpipe/player/datasource/sabr/SabrFieldAudit.java), [session](../app/src/main/java/org/schabi/newpipe/player/datasource/sabr/SabrRequestAudit.java)
and [proof](../app/src/main/java/org/schabi/newpipe/player/datasource/sabr/SabrProofAudit.java) checks keep only categorical results or
numbers in logs. [Field contract tests](../app/src/test/java/org/schabi/newpipe/player/datasource/sabr/SabrFieldContractTest.java)
check tags, multiplicity, values, nonzero starts, opaque state, invalid
inputs and redaction. The [b74 replay](../app/src/test/java/org/schabi/newpipe/player/datasource/sabr/SabrLateAudioTest.java)
uses synthetic data and checks the only A/B change on continuation requests.
Run `./gradlew -p sabr-integration testDebugUnitTest` with the
[sibling extractor checkout](README.md). Live service behavior requires
a separate playback observation.

## UMP dispatch

The reader recognizes 16 of the [47 declared IDs](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/ump_part_id.proto#L5),
including diagnostic and terminal parts. Other parts are skipped by length.
An unknown part blocks control-only continuation and redirect acceptance.
No schema is assumed for media bytes or end markers.

| Part | Name | Action |
| ---: | --- | --- |
| 0 | `UNKNOWN` | Skip • Unsupported part |
| 10 | `ONESIE_HEADER` | Skip • Unsupported part |
| 11 | `ONESIE_DATA` | Skip • Unsupported part |
| 12 | `ONESIE_ENCRYPTED_MEDIA` | Skip • Unsupported part |
| 20 | `MEDIA_HEADER` | Select and validate header, open a segment |
| 21 | `MEDIA` | Stream selected bytes by ID |
| 22 | `MEDIA_END` | Validate and commit selected segment |
| 30 | `CONFIG` | Skip • Unsupported part |
| 31 | `LIVE_METADATA` | Skip • Unsupported part |
| 32 | `HOSTNAME_CHANGE_HINT_DEPRECATED` | Skip • Unsupported part |
| 33 | `LIVE_METADATA_PROMISE` | Skip • Unsupported part |
| 34 | `LIVE_METADATA_PROMISE_CANCELLATION` | Skip • Unsupported part |
| 35 | `NEXT_REQUEST_POLICY` | Apply policy, cookie and bounded waits |
| 36 | `USTREAMER_VIDEO_AND_FORMAT_METADATA` | Skip • Unsupported part |
| 37 | `FORMAT_SELECTION_CONFIG` | Skip • Unsupported part |
| 38 | `USTREAMER_SELECTED_MEDIA_STREAM` | Skip • Unsupported part |
| 42 | `FORMAT_INITIALIZATION_METADATA` | Validate format and final segment, report declared end |
| 43 | `SABR_REDIRECT` | Validate a redirect at a clean response boundary |
| 44 | `SABR_ERROR` | Stop, log numeric code and type presence |
| 45 | `SABR_SEEK` | Stop, log numeric seek fields |
| 46 | `RELOAD_PLAYER_RESPONSE` | Stop, log parameter presence |
| 47 | `PLAYBACK_START_POLICY` | Log nested policies, guard empty-response eligibility |
| 48 | `ALLOWED_CACHED_FORMATS` | Skip • Unsupported part |
| 49 | `START_BW_SAMPLING_HINT` | Skip • Unsupported part |
| 50 | `PAUSE_BW_SAMPLING_HINT` | Skip • Unsupported part |
| 51 | `SELECTABLE_FORMATS` | Skip • Unsupported part |
| 52 | `REQUEST_IDENTIFIER` | Log token presence, guard empty-response eligibility |
| 53 | `REQUEST_CANCELLATION_POLICY` | Log cancellation thresholds, guard empty-response eligibility |
| 54 | `ONESIE_PREFETCH_REJECTION` | Skip • Unsupported part |
| 55 | `TIMELINE_CONTEXT` | Skip • Unsupported part |
| 56 | `REQUEST_PIPELINING` | Skip • Unsupported part |
| 57 | `SABR_CONTEXT_UPDATE` | Store or update opaque session contexts |
| 58 | `STREAM_PROTECTION_STATUS` | Process status independently of sample limit |
| 59 | `SABR_CONTEXT_SENDING_POLICY` | Update existing context sending decisions atomically |
| 60 | `LAWNMOWER_POLICY` | Skip • Unsupported part |
| 61 | `SABR_ACK` | Skip • Unsupported part |
| 62 | `END_OF_TRACK` | Skip • Unsupported part |
| 63 | `CACHE_LOAD_POLICY` | Skip • Unsupported part |
| 64 | `LAWNMOWER_MESSAGING_POLICY` | Skip • Unsupported part |
| 65 | `PREWARM_CONNECTION` | Skip • Unsupported part |
| 66 | `PLAYBACK_DEBUG_INFO` | Skip • Unsupported part |
| 67 | `SNACKBAR_MESSAGE` | Log numeric message ID |
| 68 | `NETWORK_TIMING` | Skip • Unsupported part |
| 69 | `CUEPOINT_LIST` | Skip • Unsupported part |
| 70 | `STITCHED_REGIONS_OF_INTEREST` | Skip • Unsupported part |
| 71 | `STITCHED_SEGMENTS_METADATA_LIST` | Skip • Unsupported part |
| 72 | `PROBE_SUCCESS` | Skip • Unsupported part |

## Field inventory

Each of the 331 fields in 65 messages is listed once by declaring message.
Nested references can occur in several places. The linked names point to the
pinned declarations. A field in an omitted parent stays absent even if its
type is used elsewhere.

| Role | Count | Meaning |
| --- | ---: | --- |
| Write | 24 | Emitted when applicable |
| Both | 6 | Written and parsed |
| Trial | 2 | Audio B and C clock, measured rate in C |
| Read | 29 | Used by the VOD reader |
| Guard | 8 | Validated or rejected |
| Log | 21 | Diagnostic only |
| Opaque | 12 | Parent bytes preserved without reading the contents |
| Omit | 113 | Unsent or inside an absent request object |
| Skip | 31 | Unsupported or unused payload fields |
| Outside | 85 | Separate transports, features or envelopes |

The 32 emitted field definitions include shared and trial fields.
No request is expected to contain every optional field.

## Requests and shared types

### [VideoPlaybackAbrRequest](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/video_playback_abr_request.proto#L12)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `client_abr_state` | optional `ClientAbrState` | Write • Per-loader playback state |
| 2 | `initialization_format_ids` | repeated `.misc.FormatId` | Write • Initialized format IDs, peer after its first committed range |
| 3 | `buffered_ranges` | repeated `BufferedRange` | Write • Completed ranges, including the peer only while it covers the playhead |
| 4 | `media_start_time_ms` | optional `uint64` | Omit • Cold open and seek use state 28 |
| 5 | `video_playback_ustreamer_config` | optional `bytes` | Write • Decode the extracted configuration once to bytes |
| 6 | `partial_segments` | repeated `PartialSegment` | Omit • Partial resume unsupported |
| 16 | `selected_audio_format_ids` | repeated `.misc.FormatId` | Write • Selected audio for this manifest |
| 17 | `selected_video_format_ids` | repeated `.misc.FormatId` | Write • Selected video in paired mode only |
| 18 | `selected_caption_format_ids` | repeated `.misc.FormatId` | Omit • Captions outside these loaders |
| 19 | `streamer_context` | optional `StreamerContext` | Write • Session-scoped client and opaque data |
| 21 | `server_stitched_dai_info` | optional `SsapPlaybackInfo` | Omit • No stitched DAI state |
| 22 | `last_video_itag` | optional `int32` | Omit • No previous quality switch tracked |
| 23 | `last_audio_itag` | optional `int32` | Omit • No previous quality switch tracked |
| 24 | `ssap_playback_infos` | repeated `SsapPlaybackInfo` | Omit • No stitched playback state |
| 25 | `unused_bloat_size_bytes` | optional `bytes` | Omit • No experimental padding |
| 1000 | `field1000` | repeated `UnknownMessage2` | Omit • Unknown extension |

### [ClientAbrState](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/client_abr_state.proto#L7)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 13 | `time_since_last_manual_format_selection_ms` | optional `int64` | Omit • No manual-selection clock |
| 14 | `last_manual_direction` | optional `sint32` | Omit • No manual direction |
| 16 | `last_manual_selected_resolution` | optional `int32` | Omit • No manual resolution history |
| 17 | `detailed_network_type` | optional `int32` | Omit • Network type unavailable here |
| 18 | `client_viewport_width` | optional `int32` | Omit • No viewport snapshot |
| 19 | `client_viewport_height` | optional `int32` | Omit • No viewport snapshot |
| 20 | `client_bitrate_cap_bytes_per_sec` | optional `int64` | Omit • No configured bitrate cap |
| 21 | `sticky_resolution` | optional `int32` | Omit • Fixed track selection |
| 22 | `client_viewport_is_flexible` | optional `bool` | Omit • No viewport snapshot |
| 23 | `bandwidth_estimate_bytes_per_sec` | optional `int64` | Omit • No bandwidth estimator in this loader |
| 24 | `min_audio_quality` | optional `.misc.AudioQuality` | Omit • Fixed audio |
| 25 | `max_audio_quality` | optional `.misc.AudioQuality` | Omit • Fixed audio |
| 26 | `video_quality_setting` | optional `.misc.VideoQualitySetting` | Omit • Fixed selection |
| 27 | `audio_route` | optional `.misc.PlaybackAudioRouteOutputType` | Omit • No output-route snapshot |
| 28 | `player_time_ms` | optional `int64` | Write • Actual playhead in ms, requested position until usable |
| 29 | `time_since_last_seek` | optional `int64` | Omit • No seek clock in the transport |
| 30 | `data_saver_mode` | optional `bool` | Omit • No data-saver input |
| 32 | `network_metered_state` | optional `.misc.NetworkMeteredState` | Omit • No metering input |
| 34 | `visibility` | optional `int32` | Omit • No mapped player visibility |
| 35 | `playback_rate` | optional `float` | Trial • C solo audio after rn=0, measured positive finite speed, wire type 5 |
| 36 | `elapsed_wall_time_ms` | optional `int64` | Trial • B and C solo audio after rn=0, monotonic ms including waits and pauses |
| 38 | `media_capabilities` | optional `MediaCapabilities` | Omit • No verified capability inventory |
| 39 | `time_since_last_action_ms` | optional `int64` | Omit • No action clock |
| 40 | `enabled_track_types_bitfield` | optional `int32` | Write • Audio loader 1, video loader 2, even in paired mode |
| 43 | `max_pacing_rate` | optional `int32` | Omit • No max pacing parameter supplied |
| 44 | `player_state` | optional `int64` | Omit • No transport mapping for player state |
| 46 | `drc_enabled` | optional `bool` | Omit • No DRC flag supplied |
| 48 | `field48` | optional `int32` | Omit • Unknown extension |
| 50 | `field50` | optional `int32` | Omit • Unknown extension |
| 51 | `field51` | optional `int32` | Omit • Unknown extension |
| 54 | `sabr_report_request_cancellation_info` | optional `int32` | Omit • No cancellation reporting |
| 56 | `disable_streaming_xhr` | optional `bool` | Omit • Native HTTP transport |
| 57 | `field57` | optional `int64` | Omit • Unknown extension |
| 58 | `prefer_vp9` | optional `bool` | Omit • AVC path |
| 59 | `av1_quality_threshold` | optional `int32` | Omit • AVC path |
| 60 | `field60` | optional `int32` | Omit • Unknown extension |
| 61 | `is_prefetch` | optional `bool` | Omit • No prefetch mode |
| 62 | `sabr_support_quality_constraints` | optional `bool` | Omit • No constraint negotiation |
| 63 | `sabr_license_constraint` | optional `bytes` | Omit • No license constraint provided |
| 64 | `allow_proxima_live_latency` | optional `int32` | Omit • VOD only |
| 66 | `sabr_force_proxima` | optional `int32` | Omit • No Proxima mode |
| 67 | `field67` | optional `int32` | Omit • Unknown extension |
| 68 | `sabr_force_max_network_interruption_duration_ms` | optional `int64` | Omit • No interruption limit provided |
| 69 | `audio_track_id` | optional `string` | Omit • No track ID passed to this loader |
| 71 | `enable_sabr_host_fallback` | optional `bool` | Omit • No host fallback flag |
| 76 | `enable_voice_boost` | optional `bool` | Omit • No voice boost flag |
| 79 | `playback_authorization` | optional `.misc.PlaybackAuthorization` | Omit • No playback authorization supplied |
| 80 | `unknown_field_80` | optional `int32` | Omit • Unknown extension |
| 85 | `supports_change_type` | optional `bool` | Omit • Native playback without SourceBuffer |
| 86 | `unknown_field_86` | optional `bool` | Omit • Unknown extension |

### [FormatId](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto#L9)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `itag` | optional `int32` | Both • Format number, positive |
| 2 | `last_modified` | optional `uint64` | Both • Positive extraction timestamp when known, signed long range |
| 3 | `xtags` | optional `string` | Both • Exact string when nonempty, never split into parameters |

### [BufferedRange](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/buffered_range.proto#L7)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `format_id` | required `.misc.FormatId` | Write • ID of this completed range |
| 2 | `start_time_ms` | required `int64` | Write • First committed start, including nonzero seek |
| 3 | `duration_ms` | required `int64` | Write • End minus start in ms |
| 4 | `start_segment_index` | required `int32` | Write • First committed number |
| 5 | `end_segment_index` | required `int32` | Write • Last committed number |
| 6 | `time_range` | optional `TimeRange` | Write • Same interval in ticks at 1000 Hz |
| 9 | `field9` | optional `UnknownMessage1` | Omit • Unknown extension |
| 11 | `field11` | optional `TimeRange` | Omit • Unknown extension |
| 12 | `field12` | optional `TimeRange` | Omit • Unknown extension |

### [TimeRange](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/time_range.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `start_ticks` | optional `int64` | Both • ms out, floor converted ticks if header 11 absent |
| 2 | `duration_ticks` | optional `int64` | Both • ms out, ceil converted ticks if header 12 absent |
| 3 | `timescale` | optional `int32` | Both • 1000 out, positive input scale for fallback |

### [StreamerContext](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/streamer_context.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `client_info` | optional `ClientInfo` | Write • Extracted WEB identity |
| 2 | `po_token` | optional `bytes` | Write • Streaming proof bytes checked locally |
| 3 | `playback_cookie` | optional `bytes` | Write • Latest opaque cookie when present |
| 4 | `field4` | optional `bytes` | Omit • Unknown extension |
| 5 | `sabr_contexts` | repeated `SabrContext` | Write • Active context entries |
| 6 | `unsent_sabr_contexts` | repeated `int32` | Write • Withheld type IDs only |
| 7 | `field7` | optional `string` | Omit • Unknown extension |
| 8 | `field8` | optional `UnknownMessage1` | Omit • Unknown extension |

### [StreamerContext.ClientInfo](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/streamer_context.proto#L5)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `hl` | optional `string` | Omit • No value supplied by this adapter |
| 12 | `device_make` | optional `string` | Omit • No value supplied by this adapter |
| 13 | `device_model` | optional `string` | Omit • No value supplied by this adapter |
| 16 | `client_name` | optional `int32` | Write • Client ID from manifest, WEB 1 |
| 17 | `client_version` | optional `string` | Write • Version from that manifest |
| 18 | `os_name` | optional `string` | Omit • No value supplied by this adapter |
| 19 | `os_version` | optional `string` | Omit • No value supplied by this adapter |

### [StreamerContext.SabrContext](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/streamer_context.proto#L15)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `type` | optional `int32` | Write • Issued type |
| 2 | `value` | optional `bytes` | Write • Exact opaque bytes |

## Received controls and media

### [MediaHeader](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/media_header.proto#L7)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `header_id` | optional `uint32` | Read • Correlate with one-byte IDs in 21 and 22 |
| 2 | `video_id` | optional `string` | Read • Match selected video identity |
| 3 | `itag` | optional `int32` | Read • Match format, reject conflict with 13 |
| 4 | `lmt` | optional `uint64` | Read • Check timestamp against nested and selected format |
| 5 | `xtags` | optional `string` | Read • Check tags against nested and selected format |
| 6 | `segment_byte_range_start` | optional `int64` | Skip • Absolute file offset unused in sequential VOD |
| 7 | `compression_type` | optional `.misc.CompressionType` | Guard • Reject nonzero selected compression |
| 8 | `is_initialization_segment` | optional `bool` | Read • Track initialization |
| 9 | `segment_num` | optional `int32` | Read • Enforce contiguous segment numbers |
| 10 | `bitrate_bps` | optional `int64` | Skip • No adaptive bitrate decision |
| 11 | `start_ms` | optional `int64` | Read • Explicit ms wins even when zero |
| 12 | `duration_ms` | optional `int64` | Read • Explicit ms wins, reject nonpositive media duration |
| 13 | `format_id` | optional `.misc.FormatId` | Read • Merge compatible format fields |
| 14 | `segment_length_bytes` | optional `int64` | Read • Validate selected length at media end |
| 15 | `time_range` | optional `TimeRange` | Read • Fallback per missing ms field |
| 16 | `segment_lmt` | optional `uint64` | Skip • Separate segment timestamp |
| 17 | `offset_from_start_of_segment` | optional `int64` | Guard • Reject nonzero partial offset |
| 18 | `partial_bytes_to_return` | optional `int64` | Guard • Reject nonzero partial length |

### [FormatInitializationMetadata](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/format_initialization_metadata.proto#L6)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `video_id` | optional `string` | Read • Match selected video |
| 2 | `format_id` | optional `.misc.FormatId` | Read • Match selected format |
| 3 | `end_time_ms` | optional `int64` | Log • Declared end in ms when present |
| 4 | `end_segment_num` | optional `int64` | Read • Required locally for VOD completion |
| 5 | `mime_type` | optional `string` | Skip • Container selected from extractor |
| 6 | `init_segment_range` | optional `.misc.Range` | Skip • No byte-range initialization request |
| 7 | `index_range` | optional `.misc.Range` | Skip • No index-range request |
| 8 | `field8` | optional `int64` | Skip • Unknown extension |
| 9 | `end_time_ticks` | optional `int64` | Skip • No tick-based duration decision |
| 10 | `end_time_timescale` | optional `int64` | Skip • No tick-based duration decision |
| 11 | `clip_id` | optional `string` | Skip • Clip identity unused |
| 12 | `format_stream` | optional `bytes` | Skip • No nested stream interpretation |

### [NextRequestPolicy](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/next_request_policy.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `target_audio_readahead_ms` | optional `int32` | Read • Audio readahead target |
| 2 | `target_video_readahead_ms` | optional `int32` | Read • Video readahead target |
| 3 | `max_time_since_last_request_ms` | optional `int32` | Read • Wall-time pacing bound and wait eligibility |
| 4 | `backoff_time_ms` | optional `int32` | Read • Bound and respect explicit delay |
| 5 | `min_audio_readahead_ms` | optional `int32` | Read • Audio reserve in policy-only waits |
| 6 | `min_video_readahead_ms` | optional `int32` | Read • Video reserve in policy-only waits |
| 7 | `playback_cookie` | optional `bytes` | Read • Keep cookie opaque and compare locally |
| 8 | `video_id` | optional `string` | Guard • Reject unrelated video |
| 9 | `send_initial_sabr_request` | optional `bool` | Guard • Restart requested stops this session |

### [SabrContextUpdate](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_context_update.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `type` | optional `int32` | Read • Positive key, at most eight retained types |
| 2 | `scope` | optional `SabrContextScope` | Guard • Scopes 1 and 4 local to the open, reject other scopes |
| 3 | `value` | optional `bytes` | Read • Opaque nonempty value |
| 4 | `send_by_default` | optional `bool` | Read • Enable by default, activation persists on overwrite |
| 5 | `write_policy` | optional `SabrContextWritePolicy` | Guard • 1 overwrite, 2 keep existing, reject others |

### [SabrContextSendingPolicy](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_context_sending_policy.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `start_policy` | repeated `int32` | Read • Start sending an existing entry |
| 2 | `stop_policy` | repeated `int32` | Read • Withhold value, list type in context 6 |
| 3 | `discard_policy` | repeated `int32` | Read • Remove both value and type |

### [StreamProtectionStatus](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/stream_protection_status.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `status` | optional `int32` | Read • Explicit status, missing or invalid stops |
| 2 | `max_retries` | optional `int32` | Log • Retry count grants no additional request |

### [PlaybackStartPolicy](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/playback_start_policy.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `start_min_readahead_policy` | optional `MinReadaheadPolicy` | Log • Startup thresholds |
| 2 | `resume_min_readahead_policy` | optional `MinReadaheadPolicy` | Log • Resume thresholds |
| 3 | `video_id` | optional `string` | Log • Presence only |
| 4 | `start_timeout_ms` | optional `int32` | Log • Startup timeout |
| 5 | `resume_timeout_ms` | optional `int32` | Log • Resume timeout |

### [PlaybackStartPolicy.MinReadaheadPolicy](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/playback_start_policy.proto#L5)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `min_bandwidth_bytes_per_sec` | optional `int32` | Log • Minimum bytes per second |
| 2 | `min_readahead_ms` | optional `int32` | Log • Minimum milliseconds |

### [RequestIdentifier](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/request_identifier.proto#L5)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `token` | optional `string` | Log • Field presence only |

### [RequestCancellationPolicy](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/request_cancellation_policy.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `policy_enforcement_interval_ms` | optional `int32` | Log • Enforcement interval |
| 2 | `items` | repeated `RequestCancellationPolicyItem` | Log • Count and lowest known minimum |
| 3 | `no_data_timeout_ms` | optional `int32` | Log • Timeout without data |

### [RequestCancellationPolicy.RequestCancellationPolicyItem](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/request_cancellation_policy.proto#L5)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `unknown_field_1` | optional `int32` | Skip • Unknown item condition |
| 2 | `unknown_field_2` | optional `int32` | Skip • Unknown item condition |
| 3 | `min_readahead_ms` | optional `int32` | Log • Lowest nonnegative threshold across items |

### [SabrRedirect](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_redirect.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `url` | optional `string` | Guard • A single URL, validate destination before next request |

### [SabrError](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_error.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `type` | optional `string` | Log • Presence only on terminal error |
| 2 | `code` | optional `int32` | Log • Numeric error code |

### [SabrSeek](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_seek.proto#L6)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `seek_media_time` | optional `int64` | Log • Server seek is terminal |
| 2 | `seek_media_timescale` | optional `int32` | Log • Server seek is terminal |
| 3 | `seek_source` | optional `.misc.SeekSource` | Log • Server seek is terminal |

### [ReloadPlaybackContext](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/reload_player_response.proto#L9)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `reload_playback_params` | optional `ReloadPlaybackParams` | Log • Parameter presence only, terminal |

### [ReloadPlaybackParams](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/reload_player_response.proto#L5)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `token` | optional `string` | Skip • No token consumption or logging |

### [SnackbarMessage](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/snackbar_message.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `id` | optional `int32` | Log • Numeric message ID only |

## Opaque or unsupported message bodies

### [AllowedCachedFormats](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/allowed_cached_formats.proto#L6)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `formats` | repeated `.misc.FormatId` | Skip • No SABR format cache |

### [AuthorizedFormat](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto#L198)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `track_type` | optional `int32` | Omit • No authorization object provided |
| 2 | `is_hdr` | optional `bool` | Omit • No authorization object provided |

### [BufferedRange.UnknownMessage1](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/buffered_range.proto#L8)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `ad_info` | repeated `AdInfo` | Omit • Unknown extension |

### [BufferedRange.UnknownMessage1.AdInfo](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/buffered_range.proto#L9)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `video_id` | optional `string` | Omit • Unknown extension |
| 2 | `lmt` | optional `uint64` | Omit • Unknown extension |

### [CryptoParams](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/crypto_params.proto#L6)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 4 | `hmac` | optional `bytes` | Outside • Separate Onesie transport |
| 5 | `iv` | optional `bytes` | Outside • Separate Onesie transport |
| 6 | `compression_type` | optional `.misc.CompressionType` | Outside • Separate Onesie transport |

### [Cuepoint](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/cuepoint.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `type` | optional `int32` | Outside • No cuepoint scheduler |
| 2 | `event` | optional `CuepointEvent` | Outside • No cuepoint scheduler |
| 3 | `total_duration_sec` | optional `double` | Outside • No cuepoint scheduler |
| 4 | `playhead_time_sec` | optional `double` | Outside • No cuepoint scheduler |
| 5 | `context` | optional `string` | Outside • No cuepoint scheduler |
| 6 | `identifier` | optional `string` | Outside • No cuepoint scheduler |
| 7 | `playhead_time_at_start_sec` | optional `double` | Outside • No cuepoint scheduler |
| 8 | `media_time_since_start_sec` | optional `double` | Outside • No cuepoint scheduler |
| 9 | `start_sequence_number` | optional `int32` | Outside • No cuepoint scheduler |

### [CuepointInfo](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/cuepoint_info.proto#L7)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `cuepoint` | optional `Cuepoint` | Outside • No cuepoint scheduler |
| 2 | `track_type` | optional `TrackType` | Outside • No cuepoint scheduler |
| 3 | `sequence_number` | optional `int32` | Outside • No cuepoint scheduler |
| 4 | `time_range` | optional `TimeRange` | Outside • No cuepoint scheduler |
| 5 | `tile_context` | optional `string` | Outside • No cuepoint scheduler |
| 6 | `unknown_field_6` | optional `int32` | Outside • No cuepoint scheduler |
| 7 | `unknown_field_7` | optional `int32` | Outside • No cuepoint scheduler |
| 8 | `opportunity_id` | optional `string` | Outside • No cuepoint scheduler |
| 9 | `serialized_prefetch_context` | optional `bytes` | Outside • No cuepoint scheduler |

### [CuepointList](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/cuepoint_list.proto#L6)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `ssap_infos` | repeated `CuepointInfo` | Outside • No cuepoint scheduler |

### [FormatSelectionConfig](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/format_selection_config.proto#L5)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 2 | `itags` | repeated `int32` | Skip • Fixed format selection |
| 3 | `video_id` | optional `string` | Skip • Fixed format selection |
| 4 | `resolution` | optional `int32` | Skip • Fixed format selection |

### [FormatXTags](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto#L38)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `xtags` | repeated `KeyValuePair` | Outside • Format tags stay intact |

### [HttpHeader](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `name` | optional `string` | Outside • HTTP headers supplied outside protobuf |
| 2 | `value` | optional `string` | Outside • HTTP headers supplied outside protobuf |

### [IdentifierToken](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto#L28)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `request_number` | optional `int32` | Outside • No token decoding |
| 5 | `field5` | optional `int32` | Outside • No token decoding |

### [InnertubeRequest](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/innertube_request.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `context` | optional `bytes` | Outside • Separate inner request |
| 2 | `encrypted_onesie_innertube_request` | optional `bytes` | Outside • Separate inner request |
| 5 | `encrypted_client_key` | optional `bytes` | Outside • Separate inner request |
| 6 | `iv` | optional `bytes` | Outside • Separate inner request |
| 7 | `hmac` | optional `bytes` | Outside • Separate inner request |
| 9 | `reverse_proxy_config` | optional `string` | Outside • Separate inner request |
| 10 | `serialize_response_as_json` | optional `bool` | Outside • Separate inner request |
| 13 | `enable_ad_placements_preroll` | optional `bool` | Outside • Separate inner request |
| 14 | `enable_compression` | optional `bool` | Outside • Separate inner request |
| 15 | `ustreamer_flags` | optional `UstreamerFlags` | Outside • Separate inner request |
| 16 | `unencrypted_onesie_innertube_request` | optional `bytes` | Outside • Separate inner request |
| 17 | `use_jsonformatter_to_parse_player_response` | optional `bool` | Outside • Separate inner request |

### [KeyValuePair](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto#L33)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `key` | optional `string` | Outside • Format tags stay intact |
| 2 | `value` | optional `string` | Outside • Format tags stay intact |

### [MediaCapabilities](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/media_capabilities.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `video_format_capabilities` | repeated `VideoFormatCapability` | Omit • Parent state 38 absent |
| 2 | `audio_format_capabilities` | repeated `AudioFormatCapability` | Omit • Parent state 38 absent |
| 4 | `per_playback_attributes` | optional `PerPlaybackAttributes` | Omit • Parent state 38 absent |
| 5 | `hdr_mode_bitmask` | optional `int32` | Omit • Parent state 38 absent |

### [MediaCapabilities.AudioFormatCapability](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/media_capabilities.proto#L24)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `audio_codec` | optional `int32` | Omit • Parent state 38 absent |
| 2 | `num_channels` | optional `int32` | Omit • Parent state 38 absent |
| 3 | `max_bitrate_bps` | optional `int32` | Omit • Parent state 38 absent |
| 6 | `spatial_capability_bitmask` | optional `int32` | Omit • Parent state 38 absent |

### [MediaCapabilities.PerPlaybackAttributes](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/media_capabilities.proto#L10)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `itag_denylist` | repeated `int32` | Omit • Parent state 38 absent |

### [MediaCapabilities.VideoFormatCapability](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/media_capabilities.proto#L14)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `video_codec` | optional `int32` | Omit • Parent state 38 absent |
| 2 | `efficient` | optional `bool` | Omit • Parent state 38 absent |
| 3 | `max_height` | optional `int32` | Omit • Parent state 38 absent |
| 4 | `max_width` | optional `int32` | Omit • Parent state 38 absent |
| 11 | `max_framerate` | optional `int32` | Omit • Parent state 38 absent |
| 12 | `max_bitrate_bps` | optional `int32` | Omit • Parent state 38 absent |
| 15 | `is_10_bit_supported` | optional `bool` | Omit • Parent state 38 absent |

### [OnesieHeader](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/onesie_header.proto#L7)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `type` | optional `OnesieHeaderType` | Outside • Separate Onesie transport |
| 2 | `video_id` | optional `string` | Outside • Separate Onesie transport |
| 3 | `itag` | optional `string` | Outside • Separate Onesie transport |
| 4 | `crypto_params` | optional `CryptoParams` | Outside • Separate Onesie transport |
| 5 | `last_modified` | optional `uint64` | Outside • Separate Onesie transport |
| 7 | `expected_media_size_bytes` | optional `int64` | Outside • Separate Onesie transport |
| 11 | `restricted_formats` | repeated `string` | Outside • Separate Onesie transport |
| 15 | `xtags` | optional `string` | Outside • Separate Onesie transport |
| 18 | `segment_num` | optional `int64` | Outside • Separate Onesie transport |
| 23 | `field23` | optional `UnknownMessage1` | Outside • Separate Onesie transport |
| 34 | `field34` | optional `UnknownMessage2` | Outside • Separate Onesie transport |

### [OnesieHeader.UnknownMessage1](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/onesie_header.proto#L8)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 2 | `video_id` | optional `string` | Outside • Separate Onesie transport |

### [OnesieHeader.UnknownMessage2](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/onesie_header.proto#L12)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `itag_denylist` | repeated `string` | Outside • Separate Onesie transport |

### [OnesieInnertubeRequest](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/onesie_innertube_request.proto#L6)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `url` | optional `string` | Outside • Separate Onesie transport |
| 2 | `headers` | repeated `misc.HttpHeader` | Outside • Separate Onesie transport |
| 3 | `body` | optional `string` | Outside • Separate Onesie transport |
| 4 | `proxied_by_trusted_bandaid` | optional `bool` | Outside • Separate Onesie transport |
| 6 | `skip_response_encryption` | optional `bool` | Outside • Separate Onesie transport |

### [OnesieInnertubeResponse](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/onesie_innertube_response.proto#L7)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `onesie_proxy_status` | optional `OnesieProxyStatus` | Outside • Separate Onesie transport |
| 2 | `http_status` | optional `int32` | Outside • Separate Onesie transport |
| 3 | `headers` | repeated `.misc.HttpHeader` | Outside • Separate Onesie transport |
| 4 | `body` | optional `bytes` | Outside • Separate Onesie transport |

### [OnesieRequest](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/onesie_request.proto#L11)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `urls` | repeated `string` | Outside • Separate Onesie transport |
| 2 | `client_abr_state` | optional `ClientAbrState` | Outside • Separate Onesie transport |
| 3 | `innertube_request` | optional `InnertubeRequest` | Outside • Separate Onesie transport |
| 4 | `onesie_ustreamer_config` | optional `bytes` | Outside • Separate Onesie transport |
| 5 | `max_vp9_height` | optional `int32` | Outside • Separate Onesie transport |
| 6 | `client_display_height` | optional `int32` | Outside • Separate Onesie transport |
| 10 | `streamer_context` | optional `StreamerContext` | Outside • Separate Onesie transport |
| 13 | `request_target` | optional `.misc.OnesieRequestTarget` | Outside • Separate Onesie transport |
| 14 | `buffered_ranges` | repeated `BufferedRange` | Outside • Separate Onesie transport |
| 15 | `reload_playback_params` | optional `ReloadPlaybackParams` | Outside • Separate Onesie transport |

### [PartialSegment](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/partial_segment.proto#L7)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `format_id` | optional `.misc.FormatId` | Omit • Partial resume unsupported |
| 2 | `lmt` | optional `uint64` | Omit • Partial resume unsupported |
| 3 | `sequence_number` | optional `int32` | Omit • Partial resume unsupported |
| 4 | `time_range` | optional `TimeRange` | Omit • Partial resume unsupported |
| 5 | `offset_from_start_of_segment` | optional `int32` | Omit • Partial resume unsupported |
| 6 | `estimated_duration_ms` | optional `uint64` | Omit • Partial resume unsupported |

### [PlaybackAuthorization](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto#L203)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `authorized_formats` | repeated `AuthorizedFormat` | Omit • No authorization object provided |
| 2 | `sabr_license_constraint` | optional `bytes` | Omit • No authorization object provided |

### [PlaybackCookie](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/playback_cookie.proto#L6)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `resolution` | optional `int32` | Opaque • Cookie transferred intact |
| 2 | `field2` | optional `int32` | Opaque • Cookie transferred intact |
| 7 | `video_fmt` | optional `.misc.FormatId` | Opaque • Cookie transferred intact |
| 8 | `audio_fmt` | optional `.misc.FormatId` | Opaque • Cookie transferred intact |

### [PrewarmConnection](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/prewarm_connection.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `url` | optional `string` | Skip • No prewarming |

### [Range](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/misc/common.proto#L15)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `legacy_start` | optional `int32` | Skip • Initialization and index ranges unused |
| 2 | `legacy_end` | optional `int32` | Skip • Initialization and index ranges unused |
| 3 | `start` | optional `int32` | Skip • Initialization and index ranges unused |
| 4 | `end` | optional `int32` | Skip • Initialization and index ranges unused |

### [SabrContextValue](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_context_update.proto#L28)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `timing` | optional `TimingInfo` | Opaque • Context transferred intact when active |
| 2 | `signature` | optional `bytes` | Opaque • Context transferred intact when active |
| 5 | `field5` | optional `int32` | Opaque • Context transferred intact when active |

### [SabrContextValue.ContentInfo](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_context_update.proto#L29)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `content_id` | optional `string` | Opaque • Context transferred intact when active |
| 2 | `content_type` | optional `int32` | Opaque • Context transferred intact when active |

### [SabrContextValue.TimingInfo](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_context_update.proto#L34)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `timestamp_ms` | optional `int64` | Opaque • Context transferred intact when active |
| 2 | `duration_ms` | optional `int32` | Opaque • Context transferred intact when active |
| 3 | `content` | optional `ContentInfo` | Opaque • Context transferred intact when active |

### [SabrLiveMetadata](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/sabr_live_metadata.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `broadcast_id` | optional `string` | Outside • No live or DVR loader |
| 3 | `head_sequence_number` | optional `int64` | Outside • No live or DVR loader |
| 4 | `head_time_ms` | optional `int64` | Outside • No live or DVR loader |
| 5 | `wall_time_ms` | optional `int64` | Outside • No live or DVR loader |
| 6 | `video_id` | optional `string` | Outside • No live or DVR loader |
| 8 | `post_live_dvr` | optional `bool` | Outside • No live or DVR loader |
| 10 | `headm` | optional `int64` | Outside • No live or DVR loader |
| 12 | `min_seekable_time_ticks` | optional `int64` | Outside • No live or DVR loader |
| 13 | `min_seekable_timescale` | optional `int32` | Outside • No live or DVR loader |
| 14 | `max_seekable_time_ticks` | optional `int64` | Outside • No live or DVR loader |
| 15 | `max_seekable_timescale` | optional `int32` | Outside • No live or DVR loader |

### [SelectableFormats](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/selectable_formats.proto#L6)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `selectable_video_format_ids` | repeated `.misc.FormatId` | Skip • Fixed format selection |
| 2 | `selectable_audio_format_ids` | repeated `.misc.FormatId` | Skip • Fixed format selection |
| 3 | `video_id` | optional `string` | Skip • Fixed format selection |
| 4 | `selectable_video_formats` | repeated `SelectableFormat` | Skip • Fixed format selection |
| 5 | `selectable_audio_formats` | repeated `SelectableFormat` | Skip • Fixed format selection |
| 6 | `selectable_caption_formats` | repeated `SelectableFormat` | Skip • Fixed format selection |
| 7 | `restricted_formats` | repeated `SelectableFormat` | Skip • Fixed format selection |

### [SelectableFormats.SelectableFormat](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/selectable_formats.proto#L7)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `format_id` | optional `.misc.FormatId` | Skip • Fixed format selection |

### [SsapPlaybackInfo](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/ssap_playback_info.proto#L4)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `ad_cpns` | repeated `string` | Omit • No stitched playback state |
| 2 | `ads_config` | optional `bytes` | Omit • No stitched playback state |
| 3 | `dai_state` | optional `string` | Omit • No stitched playback state |
| 4 | `skip_sequence` | optional `int32` | Omit • No stitched playback state |
| 5 | `unknown_field_5` | optional `int32` | Omit • No stitched playback state |
| 6 | `unknown_field_6` | optional `string` | Omit • No stitched playback state |
| 7 | `cuepoint_id` | optional `string` | Omit • No stitched playback state |
| 8 | `state` | optional `AdState` | Omit • No stitched playback state |
| 9 | `tile_context` | optional `string` | Omit • No stitched playback state |
| 10 | `start_time_ms` | optional `int64` | Omit • No stitched playback state |
| 11 | `duration_ms` | optional `int64` | Omit • No stitched playback state |

### [StreamerContext.UnknownMessage1](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/streamer_context.proto#L20)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `field1` | optional `bytes` | Omit • Unknown extension |
| 2 | `field2` | optional `UnknownInnerMessage1` | Omit • Unknown extension |

### [StreamerContext.UnknownMessage1.UnknownInnerMessage1](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/streamer_context.proto#L21)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `code` | optional `int32` | Omit • Unknown extension |
| 2 | `message` | optional `string` | Omit • Unknown extension |

### [UnknownMessage2](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/video_playback_abr_request.proto#L31)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 1 | `format_ids` | repeated `.misc.FormatId` | Omit • Unknown extension |
| 2 | `ud` | repeated `BufferedRange` | Omit • Unknown extension |
| 3 | `clip_id` | optional `string` | Omit • Unknown extension |

### [UstreamerFlags](https://github.com/LuanRT/googlevideo/blob/407a418cf23d2a17fb82d32ca3b04a8bc0521bb0/protos/video_streaming/innertube_request.proto#L19)

| Tag | Field | Cardinality and type | Use |
| ---: | --- | --- | --- |
| 2 | `send_video_playback_config` | optional `bool` | Outside • Separate inner request |
