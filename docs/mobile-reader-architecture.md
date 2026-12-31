# Mobile Reader Architecture

Status: Current architecture contract; acceptance requires evidence for the tested revision

This document is the authoritative architecture contract for the native Reader
and Reader v5 cross-platform progress integration. ADR 0028 owns the position
wire boundary. Historical Reader v4 exactness and conflict rules are not
compatibility requirements.

## 1. Scope and position ownership

The Reader capability supports these presentation morphologies:

- reflowable publications use the Locator emitted by Readium;
- PDF and comics use their navigator Locator and page presentation;
- audio uses file/chapter identity and playback milliseconds.

The active Reader engine exclusively defines the Locator. Application code does
not prove that it contains a selector, fragment, text anchor, page or other
application-defined identity. A valid engine Locator can contain empty text and
unknown fields.

The native apps do not embed the Web Reader. Web, Android, and iOS share semantics and wire contracts while keeping platform-owned engines and local exact stores.

## 2. Dependency direction

```text
presentation -> Reader application ports/use cases -> Reader domain
engine/storage/network adapters -> Reader application ports + domain
composition root -> presentation + application + adapters
```

Shared Reader domain code must not import UI, Android/iOS, Readium, browser,
filesystem, HTTP, or database types. Engine Locators cross the shared boundary as
opaque JSON objects. Other capabilities use only Reader public APIs.

## 3. Publication diagnostics and progress identity

Reader v5 retains these Publication diagnostics:

- source revision metadata (size and modification time in the backend Publication revision);
- parser identifier which generated the Publication content structure;
- normalization identifier which generated stable reading order, hrefs, and DOM.

Navigator SDK versions are build diagnostics and are not added to the Locator
wire object. None of these fingerprint fields participates in reading-progress
ownership or validation. Progress is
owned by the server-authorized `bookId + resourceId`; an asset, parser, or
normalization change does not create a new progress slot or block restoration.

Parser and normalization identifiers are diagnostics defined by the current
format adapters and generated contracts. Chapter structure, target hrefs and
identity follow [Unified chapter parsing](mobile-reader-architecture.md#统一章节核心); this
page does not maintain a second catalog of version strings.

The original library file is immutable and is the only persisted Reader artifact.
Reader bootstrap, download, cache and recovery never create a derived EPUB, ZIP or
unpacked publication directory. Every first-party reflowable Reader validates and
opens a complete original through its local parser. MOBI-family and TXT parsers expose
bounded virtual Publication resources in memory; EPUB reads its original ZIP through
a bounded local fetcher. `packages/reader-contracts/reader-safety-policy.json`
owns all safety decisions. Delivery applies generated decisions and platform
defenses; `SANITIZE` may remove dangerous authored content from the in-memory
Publication but never changes the stored original or persists a derivative.

The exact local progress record identity is:

```text
serverIdentity + userId + clientId + bookId + resourceId
```

`authorizationVersion` is deliberately absent. Reauthentication does not hide a
valid position for the same client, book, and resource. A different account,
client, server, book, or resource cannot reuse that exact record.

## 4. ReaderPositionReport

Reader v5 stores one `ReaderPositionReport` containing:

- the complete opaque JSON-object Locator serialized by the active engine;
- `displayPercent` and normalized `totalProgression` reported independently;
- nullable current href, chapter, page and playback presentation.

The Locator's compact UTF-8 representation is limited to 64 KiB. Empty strings,
nulls and unknown extensions are preserved. No component outside the Reader
adapter reads its keys. Presentation is never used for navigation, and Locator
fields are never used to calculate presentation.

## 5. Reader v5 server contract

First-party Reader state APIs use v5:

```text
GET /api/reader/v5/resources/{resourceId}/bootstrap
GET /api/reader/v5/resources/{resourceId}/progress
PUT /api/reader/v5/resources/{resourceId}/progress
GET|PUT /api/reader/v5/resources/{resourceId}/reading-status
GET|PUT /api/reader/v5/resources/{resourceId}/bookmarks
GET     /api/reader/v5/resources/{resourceId}/annotations?after={revision}
PUT     /api/reader/v5/resources/{resourceId}/annotations
GET     /api/reader/v5/annotations
```

The v5 router also exposes publication and comic delivery endpoints; this list
covers bootstrap and state synchronization, not media delivery. Reader v4 routes
return `410 Gone`; v1–v3 routers are not mounted. Mobile compatibility advertises
`readerV5=true` and schema version 5.

The progress request contains:

```json
{
  "schemaVersion": 5,
  "clientId": "stable-client-id",
  "mutationId": "58a3ac3c-52d0-41ed-9c85-0524b532f25b",
  "capturedAtEpochMillis": 1786500000000,
  "position": {
    "locator": {},
    "presentation": {
      "displayPercent": 99,
      "totalProgression": 0.99,
      "currentHref": "OEBPS/Text/backcover.xhtml",
      "chapter": {"navigationKey": "chapter-19", "href": "OEBPS/Text/backcover.xhtml", "title": "封底", "index": 19},
      "page": null,
      "playback": null
    }
  }
}
```

The response contains `acceptedRevision` and the current snapshot. The server
does not reject a Locator because an application-defined anchor is absent.

The lightweight progress GET returns the current snapshot or `null`. It emits a
revision ETag and accepts `If-None-Match`; unchanged state returns `304`. It is
used only while a Reader session is open and is checked after opening, on
foreground entry, and on network recovery. There is no polling, WebSocket, or SSE.

## 6. Server persistence

Reader v5 has independent current-snapshot and mutation-receipt tables. Revision
increases monotonically in transaction commit order. Mutation receipts make
retries idempotent.

The repository saves:

- the opaque Locator JSON and client-reported presentation;
- client and mutation identity;
- client capture time for diagnostics only;
- the current revision and server receive time;
- a digest used only to detect mutation-id reuse.

There is no `baseRevision`. The last successfully committed mutation is current.
The authorized book and resource are the progress identity. Locator content and
Publication fingerprint differences never reject a progress read or write. v4
rows are left untouched and are never read by v5.

## 7. Local save and upload

All clients implement the same lifecycle:

1. The engine emits a real location change.
2. The adapter persists real movement without indefinitely resetting a trailing
   debounce. Continuous movement must retain a new local capture within
   `reader-progress-timing.json`'s `maxUnsavedIntervalMillis`; duplicate-position
   suppression and the existing latest-only upload slot remain separate concerns.
3. One timestamp is created.
4. The complete position report is committed locally.
5. The position report and latest-only pending mutation commit atomically.
6. Only after local commit, one single-flight v5 PUT is attempted.
7. Success clears only the pending mutation named by the acknowledgement.
8. Network failure preserves the same mutation id and request body for retry.

Each platform retries durable pending work on network recovery, foreground entry,
and Reader exit. During an in-flight request, one durable latest slot retains
only the newest report. Pending state survives termination. Preference reflow is
not user movement, but any Locator emitted for a real Reader location change can
be uploaded without application exactness proof.

## 8. Startup and session restoration policy

An explicit deep link, chapter/page request, or bookmark always wins. An authenticated
Reader entry fetches a fresh lightweight bootstrap when network is available.
When content is already local, bootstrap and local parsing remain independent.
The deterministic order is explicit target, local pending v5 report, server v5
report, then publication start. A pending state for another book or resource is
ignored.

The selected Locator is deserialized and passed directly to the active SDK.
Presentation fields never participate. If the SDK rejects or cannot navigate to
it, the client reports `LOCATION_RESTORE_FAILED` and does not repair or overwrite
the saved value. A newer remote write never moves an already open Reader; it is
considered on the next entry.

For comics, restoration and bookmark jumps use the same physical page lookup.
Match the Locator href in the active reading order after removing the query and
fragment. When the link no longer matches, a valid one-based
`locations.position` may identify the page. This also supports Android Readium
links containing only `locations.progression`. The layout direction, spread
and displayed percentage do not determine the target. An unsuccessful lookup
leaves the saved position intact. Restoring a server snapshot records its
revision locally without publishing a new position.

## 9. Local persistence

Reader v5 uses a new local persistence namespace. No v4 progress, pending
mutation or conflict document is imported, scanned, reset or re-uploaded. Reader
preferences, local imports and completed Downloads are separate capabilities and
are not removed by the protocol cutover.

Native Downloads and the Web Reader publication store verify the original authorized
file before a reflowable Reader opens it. Parser and normalization identifiers remain
diagnostics and never create a second persisted reading representation.

## 10. Platform adapters

Android uses Readium Kotlin Toolkit 3.3.0. iOS pins official Readium Swift Toolkit 3.9.0 to revision `de07026e9f825a5791f27a7ac4cd6bb1a784ab8d`. Both serialize the complete public Readium Locator directly into the opaque v5 field. They add no engine/platform/version wrapper and do not project Locator anchors into shared domain fields.

`apps/mobile/iosApp/verify_readium.py` checks the iOS revision and lock.
SDK source remains unmodified; use public APIs and verify preference changes,
preloaded/revisited chapters and rendering on a physical iOS device.

Web uses Readium TS. Its version-locked same-origin iframe bridge is isolated
behind the adapter and emits the public location-change Locator as one object;
failure to read the frame fails closed and disables position capture. Reflowable source
resources come from the account/version-scoped browser original store, never a
server RWPM or chapter endpoint.

The shared `ReaderDeliveryMode` has three values. `DOWNLOAD_ORIGINAL` covers EPUB,
FB2, TXT, MOBI, AZW, AZW3 and PRC; `STREAM` covers PDF and comics; unsupported
formats do not enter Reader. The former online-readability gate and online-limit
fallback are removed. PDF delivery follows `PDF.RANGE_PROTOCOL` and rejects an
ignored Range before body consumption. Native PDFium engine requests are distinct
from HTTP spans: requests that exceed the 8 MiB volatile cache route to the canonical
Downloads runtime, then install the verified local file in the same PDFium session.
Web pdf.js and comic page delivery remain online-first.

Android and iOS use the repository-owned PDFium adapter for both local and streamed
PDF opening. The former local Readium/PDFKit versus remote PDFium split is removed.
Web continues using pdf.js. These engines expose normalized findings to the same
generated PDF policy; SDK defaults may not silently enable actions forbidden by
`PDF.DISABLE_ACTIVE_CONTENT`.

PDF text tools run on demand. Web and PWA use the pdf.js text layer. iOS reads
glyphs from the open PDFium document on the existing serial executor. Rebuild
the local [iOS wrapper](../apps/mobile/native/pdfium/README.md) when updating
from a revision without the text API. The pinned Android AAR exposes rendering
only. Android gets text and glyph bounds from its signed-in library server one
page at a time, including for a downloaded original. Deploy the matching API
before enabling those tools. Matching stays on the device. With no connection,
Android can still recognize a rendered page or region locally.

The [PDF text anchor](../packages/reader-contracts/README.md#pdf-text-tools)
belongs to the existing notebook. Scroll position, search hits and temporary
speech decorations stay separate. OCR starts only from an explicit page or
region action. It uses the comic reader's on-device recognizer. Browser OCR
assets and language packs load on first use. An external dictionary or
translator receives text only after the user selects that service.

Native Reader uses `ReaderLaunchCoordinator` for verified-local, required-download,
stream and unavailable decisions. Native admission uses
`COMMON.ORIGINAL_MAX_BYTES`; IMAGE_DIR member totals use the applicable comic
budget rules. This is not a guarantee that every admitted file can open. Whole-array
platform limits, XML/decompression/image safety limits and engine failures remain
independent. No synthetic chapter splitting, format conversion, persisted unpacked
publication, new indexing or incremental parser is introduced.

Every missing reflowable original selects the visible loading transition. It observes
or creates an account-owned Downloads task and shows cover/title, queue/download/parse
states, real bytes and percentage, cancel and retry without an explanatory download
reason. The only native complete-file transfer remains `DownloadResourceRuntime` /
`KtorDownloadsGateway`; Reader has no download adapter of its own. Verified artifacts
open without network and remain managed by Downloads. Closing detaches the launch and
pauses only its owned transfer; late completion cannot open a closed or different-account
reader. A missing/stale artifact is rebuilt through Downloads, while local parse failure
never loops or redownloads. PDFium's transparent materialization has no transition UI
and creates a normal Download Center task that continues after Reader close; ordinary
PDF errors and all comic errors do not select it.

The original chapter target, or the latest persisted Reader progress, is restored after download using the existing progress owner. All file lengths, offsets and totals use 64-bit arithmetic. Product admission policy is passed to C through explicit open options; no duplicated native file gate remains in Reader. TXT/FB2 full materialization and MOBI parser memory behavior remain existing engine constraints; OS memory termination cannot be reliably recovered.

Reader v5 bootstrap for a reflowable resource is metadata/progress only. It neither
opens a Publication nor materializes navigation and it exposes no manifest, positions
or chapter-resource URL. Server parsers remain bounded infrastructure for import,
metadata and content safety; they never validate progress Locator fields and are not a first-party
body-delivery fallback. Corruption, authentication and parser-limit errors remain
distinct.

Web stores complete originals in a dedicated Reader IndexedDB adapter, shared by HTTP
and HTTPS, keyed by
authorization namespace, resource, asset and `size:mtime` version. It has no persistent
download task, pause or resume state. Cancellation aborts and deletes the incomplete
artifact; a later attempt starts at zero. Each transfer persists at most 1 MiB per chunk
and publishes its completion metadata in a transaction after full validation. Writes
and publication check the database session epoch, so logout or authorization changes
invalidate old transfers across tabs. Incomplete artifacts are never opened; session
clearing removes them. Legacy Reader Cache Storage entries are removed where available
without migration; the next open downloads again. Chapter and MOBI WASM SHA-256 checks
share an HTTP-compatible implementation and remain mandatory.
Cold opening still requires fresh authorization
and Reader metadata. See ADR 0025.

FB2 adapters retain mixed content, nested navigation, inline formatting,
images and internal links in memory. Chapter targets and body partitioning follow
the [shared chapter core](mobile-reader-architecture.md#统一章节核心), with cross-binding
fixtures under `packages/reader-contracts/fixtures`. XML and Base64 decoding
remain adapter responsibilities under the generated safety policy.

Every reflowable native Publication uses its parser-specific local positions service.
The Web local adapters generate the same stable reading-order href and locator contract.
These logical positions
support explicit scrubber navigation. They are reported independently in
presentation and never replace the engine Locator. Parser validation exceptions crossing KMP into
Swift must be declared with `@Throws` and mapped to a stable Reader error,
including blank/invalid TXT input.

Library persists and exposes MOBI-family originals only by their exact
`MOBI`/`AZW`/`AZW3`/`PRC` format. Reader bootstrap, required download, local opening and
restoration use that exact value directly. Generic `KINDLE` is unsupported
and is never inferred from a filename or accepted as an online/offline format.

Pinned libmobi's legacy MOBI6 HTML can omit the XHTML default namespace and the
`mbp` prefix declaration. Native adapters bind these on the root element before
the security decorator, otherwise WebKit can render an XML error document.
`MobiMarkupEnvelope` changes only the XML envelope in memory. Existing namespace
declarations are preserved. The safety adapter may subsequently sanitize the
in-memory body under ADR 0026; original bytes and resource hrefs remain unchanged,
and any semantic projection change requires a new normalization identifier. This
is not a conversion artifact.

Native original downloads use Downloads' public DownloadResourceRuntime only.
Its descriptor comes from Library Resource/Asset metadata, independently of Reader
bootstrap. Android and iOS adapt storage, notifications and lifecycle; task creation,
identity/version deduplication, pause, resume, retry, transfer validation, atomic
publication and completion registration have one shared owner. Single files and
IMAGE_DIR page sets share one transfer mechanism; only resource organization differs.
Web uses the same original-asset descriptor and media contract through its Reader-owned
browser publication store.
The asset response carries `X-Asset-Version` (`sizeBytes:mtimeMillis`). Explicit
Downloads sends the expected version on initial and resumed transfers. A mismatch
returns `412 ASSET_VERSION_CHANGED` before streaming; the client rejects a missing
or mismatched version header before opening a sink. This is independent of weak
ETag cache validation and never falls back to server-delivered reflowable bodies.

Reader opens completed original artifacts through Downloads' public contract. Native
Reader selects the transition for every missing reflowable original. Ordinary PDF and
comic retries request the failed page/range and never create an implicit task. Web Reader
performs its original-file transfer directly into the browser store and reads that body.
Only obsolete online body caches/partials with identifiable provenance are removed;
manual Downloads and local imports remain separate from the v5 progress namespace.

## 11. Verification requirements

Automated contracts must cover:

- mutation idempotency, mutation-id reuse rejection and monotonic revisions assigned in server commit order;
- deterministic non-blocking startup restoration: explicit target, local pending v5 report, server v5 report, then publication start;
- absence of `baseRevision`, revision-conflict `409`, local/cloud/cancel dialogs and remote exactness arbitration (mutation-id reuse still returns its dedicated `409`);
- progress GET null/200/304 and revision ETag;
- continuous movement reaching durable local storage within the generated maximum
  unsaved interval, plus an early exit flushing the last captured position;
- single-flight latest-slot behavior;
- network failure preserving the latest durable pending mutation;
- all four Locator JSON round trips preserving empty, null and unknown values;
- presentation disagreement never causing Locator rejection or server recomputation;
- identical book/resource progress surviving Publication fingerprint changes;
- PDF, comic and audio Locator plus presentation snapshots;
- v4 `410 Gone`, absence of v1–v3 routers and first-party v5-only paths;
- process-death recovery for pending state and fresh session reconstruction from bootstrap.
- Nav-to-NCX fallback, invalid navigation-node filtering, and body failure independence;
- source bytes remaining unchanged and no Reader derivative directory being created;
- MOBI/TXT in-memory Publication href and Locator conformance across platforms;
- a slow original response showing increasing bytes/percentage while Reader remains unopened,
  followed by local reading with manifest/positions/chapter endpoints blocked;
- interrupted responses, malformed length/version/MIME, cancellation without partial
  publication, cache/task reuse, missing-file rebuild and account isolation;
- native required-download deduplication, resume, cancellation, storage failure,
  original target/progress restoration and no late opening after cancellation/account change;
- PDF/comic online retries and audio playback creating no implicit reflowable download task;
- below / exactly at / above `COMMON.ORIGINAL_MAX_BYTES`, 64-bit totals and known allocation guards;
- local parse failure without automatic redownload or online/local loops;
- actual novel EPUB plus independent TXT measurements: original transfer, local parse,
  first readable view, transferred bytes and parser memory. Results must identify
  platform/device and distinguish measured evidence from pending acceptance.

Android acceptance includes building and deploying the debug APK to an explicitly selected physical Android device, cold launching it, and running relevant instrumentation. iOS acceptance must use an `iosArm64`/`iphoneos` build and a connected physical iPhone or iPad. Simulator evidence is prohibited. Linux KMP compilation is useful static evidence but is not iOS runtime acceptance.

## 12. Security and observability

Reader routes preserve resource authorization and anti-enumeration behavior.
Locator JSON is checked only as an object and for the 64 KiB transport/storage
bound; its fields are not validated or mapped. Logs may contain stable
user/resource/correlation identifiers, revision, byte count and outcome codes,
but never book text, cookies, tokens, Locator payloads, or private paths.

The versioned Reader safety contract in `packages/reader-contracts` is the sole
owner of formats/MIME, limits, algorithms, `ruleId`, filtering actions and error
codes across backend, Web, Android and iOS. KMP exposes generated policy data to
iOS through `ErmaoShared`. Native/Web code implements only fact detectors,
generated decisions and declared platform defenses; it never carries a private
allowlist, threshold or fallback parser. Unavailable enforcement is an explicit
`ENGINE_*` or `PLATFORM_*` conformance failure. The contract is bundled and its
canonical digest is checked by CI; Reader bootstrap does not negotiate it.
Schema v2 / Policy v4 defaults to content ALLOW with concrete risk blacklists.
Format/MIME maps describe adapter capabilities; existing capacity budgets are
unchanged. Generated outcomes distinguish security, capability, integrity,
resource limits and missing implementation defenses. Unknown authored values
are not security failures. Control XML is preprocessed through a protected
ContainerAsset before PublicationOpener.open; later body and resource reads use
the same container. Optional damage is isolated. The open owns its error session
and disposes it on close, cancellation or account switch. Cache reopening and
retry never bypass current checks. Normalization v4 is diagnostic only and does
not migrate or reset opaque Reader v5 progress. iOS must execute its actual
adapter tests on a physical device; KMP reports cannot fill that obligation.


The Reader shell remains native and owns lifecycle, accessibility, back/close,
navigation controls, table of contents, and preferences. Readium internals are
engine implementation details and never become an unrestricted application
bridge.

Typography changes are owned entirely by Readium: the native adapter submits
preferences using the public SDK API and lets Readium perform layout,
repagination and position retention. Do not intercept font changes to capture
text anchors, manipulate selections, seek back, scroll the DOM, poll layout or
introduce a reflow/loading state. Tests may verify submitted and rendered
preferences, but must not require custom character/paragraph retention across
reflow. Existing adapter workarounds are migration debt and must not be copied
or extended. Explicit TOC navigation remains an application-owned user action.

Mobile TOC selection uses the shared `resolveCurrentReaderNavigationEntryId`
navigation matcher with native locator href, fragments and selector. An exact
anchor wins over a resource target; a child wins over its parent for the same
target. Ambiguous or absent matches have no selected item. This ID is transient
presentation state and never changes the opaque v5 position contract.
Each TOC opening centers that same ID once after navigation data is ready.
Manual scrolling and sheet resizing do not repeat the positioning. Android keeps
`LazyColumn`; iOS keeps `List` with `ScrollViewReader`. Both show continuous rows,
16 logical units of indentation per depth and control-label typography, preserving
authored titles and system font scaling. Native bottom sheets own partial/full
expansion and nested scrolling for contents, bookmarks, appearance and settings;
the Reader does not implement custom sheet gestures. Android uses one persistent
Material3 `BottomSheetScaffold` for both the compact controls and selected panels;
its four tabs stay visible, with progress in the compact state and panel content
replacing progress after selection. Closing a panel restores progress. The visible
content height reads
the native offset during measurement so the footer stays fixed during dragging,
without feeding global layout coordinates back into composition.

## 13. Unified reader settings

`packages/reader-contracts/reader-settings.json` is the only settings catalog.
Its ordered sections, stable IDs, Chinese/English labels, options, numeric
bounds, reading morphologies, availability rules and disabled reasons generate
the Web and KMP metadata and resolvers. Native sheets remain SwiftUI/Compose.
iOS obtains the same metadata and availability decisions through KMP and resolves
generated native localization keys. Platform adapters may map editable field
names and SDK capabilities, but must not maintain an independent setting list or
availability policy. `generate-reader-settings.py --check` detects metadata,
localization and iOS field-binding drift; the Web pretest gate runs it.

Preference storage is version **6**, independent of the Reader **v5** position
protocol. The device, server and account identify the local namespace. A record
without the current `schemaVersion` or one rejected by the current decoder is
ignored. Legal custom values remain visible even when they are outside the
presets.

Reflowable books share local preferences within that namespace. Edits and
reset take effect on this device. Each connected reader publishes its own
copy on opening, editing, and reconnecting. Offline edits remain in the
local settings store and are republished when the reader resumes. No reader
automatically applies another device's copy. Archived scope overrides are
not consulted. Positions, bookmarks and notes keep their own sync behavior.

The authenticated Reader v5 `/device-settings` endpoint lists device names,
IDs and update times for the current account. GET on `/device-settings/{id}`
reads one copy. PUT replaces just that copy and returns the missing file IDs.
Files use the existing account-scoped `/preference-files/{id}` endpoint.
A browser profile and an installed PWA sharing the same origin and storage
use the same reader client ID.

In Reading settings, choose Sync reading settings, select a source device,
check categories or select all, and apply. The settings generator defines the
same seven categories for Web and shared mobile. Only selected fields change.
Font and theme libraries are merged by ID. Missing files in the chosen
categories must download before committing the copy. The resulting device
settings are saved and published through the normal edit path.

The sole publisher setting is `preservePublisherStyles`, displayed as
“出版方样式” / “Publisher Styles” under Advanced Settings → Paragraph and Content
Styles. Native engines receive their public `publisherStyles` preference.
Publication-specific effectiveness comes from the SDK preference editor. Web
implements the same bounded semantic at its presentation boundary: enabling it
releases publisher-owned font family, weight, letter spacing, line height,
paragraph indentation/spacing and alignment. Theme colors, font size, page
geometry, reading mode and spread remain reader-owned. All clients retain the
saved values. Web and Android keep the released controls visible. iOS hides
them until they apply again. Disabling Publisher Styles restores those values
without reopening or navigating the publication.

`textPageWidth`, `comicPageWidth` and `pdfPageWidth` are logical widths: CSS px
on Web, dp on Android and pt on iOS. At an available width of 640 or less the
Navigator uses the full width and the control is contextually unavailable. On
wider layouts only the Navigator content container is centered and constrained
to `min(availableWidth, savedWidth)`; controls, gestures and safe areas retain
the full viewport. The surrounding canvas uses the active Reader palette.

Android's optional E Ink mode is a local appearance override for the Reader and its
controls. It uses the high-contrast palette and suppresses app-owned animations.
It defaults to off and preserves the selected theme, system mode and page-turn
preferences. The generated Android catalog includes this switch. Web and iOS
retain the common settings. Existing V6 records remain valid.

The five built-in themes and Web option values remain authoritative. Appearance contains
text typography or comic/PDF page width and zoom; Settings contains interface,
page turning, format layout, text optimization and the unified advanced groups.
The native-only gesture-animation setting is removed. On iOS, display only
controls and options that are effective for the current publication, viewport,
preferences and renderer. Omit empty groups and implementation messages.
The reflowable reader uses the SDK's fixed swipe behavior. PDF and paginated
comics expose the native swipe switch. Android keeps unsupported controls in
place and explains a fixed swipe behavior. Native command animation controls
public navigation options independently of the engine's swipe animation.

Android and iOS both use the existing preference writer and session:
**edit → persist locally → submit necessary public SDK preferences**. Submission
is not a pagination-completion signal. Preference changes must not poll for
layout, capture/compare visible paragraphs, navigate to restore an anchor, roll
back the renderer, recreate a Navigator, reopen/download a book, or introduce
settings loading UI. Genuine save/SDK errors remain errors. Normal opening,
TOC/bookmark jumps and exact progress restoration retain their own workflows.
Preference reflow observations remain excluded from progress persistence.

In continuous scrolling mode, app-owned Previous/Next commands move the current
content viewport by the shared navigation-policy fraction. At a resource edge
they navigate to the adjacent original reading-order resource and position its
near edge; the first and last resources do not wrap. Toolbar, tap-zone and
keyboard commands share the existing session navigation queue and link-navigation
owner, while left/right preserve LTR/RTL semantics. Native adapters use bounded,
one-shot WebView geometry operations because the SDK has no public viewport-turn
command; they do not rewrite publication content or recreate the Navigator.
Paginated commands retain the SDK's ordinary page-turn behavior. This rule does
not alter SDK-owned VoiceOver scrolling.

`apps/web/public/fonts/reader` remains the licensed font resource owner. The three
built-in font choices are PingFang, Songti and Kaiti. Native PingFang maps to Source Han
Sans, Songti to Source Han Serif and Kaiti to LXGW WenKai, through the existing
public font declarations. Identical labels
do not promise identical glyph metrics across platforms. SDK sources remain
unmodified and versions follow the approved baseline in section 10 (iOS 3.9.0);
no private API or layout compensation is added.

Platform capability resolvers keep unsupported settings visible but unavailable;
UI must distinguish stored preferences from effective engine behavior.

Compilation is not proof of rendering effectiveness. Verification must include
the generated-contract check, platform tests and the relevant real-reader path.

### Reading controls for reflowable text

The nine tap zones, keyboard bindings, mouse wheel and side buttons dispatch
the same actions as the reader controls. Links, selections and open panels
keep their own input. A visible menu button remains available if the reader
assigns every zone to another action. The status area can show the book,
chapter, time and progress. Web brightness affects the reading surface,
Android adjusts the reader window and iOS restores the prior screen brightness
when reading is suspended or closed.

Automatic reading uses the session's page command in paginated mode. In
continuous mode the shared document script advances the visible viewport
by elapsed time, then hands each chapter boundary to normal navigation.
Manual interaction, backgrounding and speech pause automatic reading.
Resuming uses the current layout and starts at the visible position.
Illustrations open from already rendered pixels, with zoom, pan, save and
platform sharing. Neither feature opens a separate publication.

### Text search, bookmarks and annotations

Reflowable EPUB, TXT, FB2, MOBI, AZW, AZW3 and PRC use the local publication.
Search scans the reading order incrementally, with an optional restriction to the
current chapter. Each new query cancels its predecessor. Search history stays on
the device. Previewing a match, bookmark or annotation uses the same temporary
visit as the contents panel. Returning restores the original location. Choosing
to continue reading commits the new location. Permanent marks, search matches,
the active match, speech and temporary focus occupy independent layers.

In reflowable books and text PDFs, marking a selection saves it immediately
and opens the color and style controls. Each choice updates the same annotation.
Writing a note from these controls keeps its ID and passage. Starting a note
directly from a selection leaves it unsaved until the reader chooses Save.
New marks and note drafts reuse the last color and style saved on this device
for the current account, across books. Text-only edits, filters, discarded drafts
and incoming sync changes leave that preference unchanged.

Bookmarks use the Reader v5 `ReaderPositionReport`. The reader captures the
visible sentence and context in the Locator when available. The name, date and
chapter remain independent of that excerpt. Clients silently skip incompatible
entries and never replay a partially decoded pending set. Each edit stores the
local collection and latest pending snapshot together before a whole-set PUT.
A newer edit supersedes an in-flight snapshot. A successful refresh with no
pending local edit adopts the remote collection, including renames and removals.

Annotations sync individually within the signed-in account and resource. The
shared mobile notebook and the Web notebook persist local edits before upload.
A pull advances the resource cursor. A write acknowledges only its own note so
a simultaneous edit to another note is still visible to the next pull. The server
retains deletion revisions. An unresolved edit stays available for comparison
and can be saved as a separate note. The library list omits Locators. Opening a
note loads its resource and checks the source edition before placing a mark.
A changed edition leaves the original quote and comment available for reading,
export and an explicit search for the passage.

Bookmarks use the Reader v5 `ReaderPositionReport`. Local state is isolated by
`serverIdentity + userId + resourceId + assetId + contentFingerprint`. The engine
Locator and its independent presentation travel together. Each comic page has
one bookmark identity derived from its reading-order href and zero-based index.
Different Locator encodings for the same page resolve to that identity. See
`packages/reader-contracts/fixtures/comic-locator-v1.json` and
`packages/reader-contracts/fixtures/comic-bookmarks-v1.json`.

Before uploading, persist the local collection and the IDs changed on this
device together. An ID can remain pending after its bookmark is removed, even
when the collection is empty. A fresh GET supplies all untouched entries. Apply
local changes only to the pending IDs so a stale cache cannot restore a remote
deletion. The mobile clients share this behavior in KMP. A legacy mobile
snapshot with a pending whole set but no per-ID history retains its original
replacement semantics until acknowledged.

GET and PUT return a collection ETag. Send it in `If-Match` on the next
whole-set PUT. A 412 response leaves the server collection unchanged. Reload
the collection, reapply pending edits and retry. Older clients can still PUT
without a precondition. With an older server, refresh before writing when
possible. Keep one write in flight per reader and clear pending state only for
the snapshot it acknowledged. Offline edits remain visible as pending until
synchronization succeeds.

### Comic layout, previews and volume changes

The device preference namespace also holds per-book comic overrides. Volumes
of a book share flow, manual direction, wide-page treatment and margin trimming.
Portrait and landscape have independent spread and fit settings. Forced single
pages belong to the volume. Reset clears the current book's overrides along
with the existing device reset. Direction falls back to the volume's explicit
ComicInfo declaration, then the device default. On first resume inside a long
image, a reader with no book override can start continuous scrolling without
persisting that choice.

The page index, reading-order href and bookmark ID refer to the original image.
A wide-page half, a cropped region or a forced single changes only presentation.
KMP maps logical indices to archive entries before the native decoder reads
bytes. Both native readers and the service use the cases in
`packages/reader-contracts/fixtures/comic-archive-v1.json`. The Web and KMP
layout and scroll cases live in `comic-presentation-v1.json` in the same directory.

Guided reading frames one region of the decoded physical page at a time.
The toolbar enters the mode. Double tap keeps its zoom behavior unless the
reader selects guided reading in the device settings. Holding two fingers
shows the source page with the current region highlighted. Moving past the
last region advances to the next image, and moving before the first region
returns to the last region of the previous image. The same rule applies at
volume boundaries. A page without reliable boundaries stays whole.

The active mode belongs to the book on this device. A saved region index and
normalized focus point apply only to the matching resource and physical page.
Use the point to keep the same subject through rotation or a change in reading
direction. Moving within a page leaves its Locator and reading line unchanged.
Exiting restores the configured spread, crop or continuous layout.

The shared Kotlin reader detects regions on a grayscale sample with each
dimension capped at 512 pixels. Android and iOS call it directly. Web and PWA
use the Kotlin/JS output of the same detector and point lookup. After editing
those inputs, set `KOTLIN_HOME` to the Kotlin distribution pinned in
`apps/mobile/gradle/libs.versions.toml` and run `pnpm build:comic-panels` in
`apps/web`. The Web pretest checks both generated files. The shared examples
are in [comic-panels-v1.json](../packages/reader-contracts/fixtures/comic-panels-v1.json).

In continuous mode the Locator's local progression is the visible top edge
within the displayed image divided by the image height. Restore it after
measurement. The display percentage accounts for the visible viewport so a
single tall image reaches completion at its bottom. Resizing, restoring and
previewing a page do not publish reading progress. Only a committed selection
changes the current location. Online previews use the versioned preview
endpoint. A local publication reads previews from its own page resources.

The reader orders authorized resources of the same book and reader type by
their full numeric volume index, including zero and fractional values.
Unnumbered items follow all numbered volumes. Within each tied group, the
visible directory order fills the slots occupied by entries from that
directory. Other slots retain their order by sort order, case-folded title
and resource ID. Web and KMP share the [order examples](../packages/reader-contracts/fixtures/reader-volume-order-v1.json).
Skipping finished volumes accounts for pending progress on forward turns
and subsequent downloads. A backward turn can still reach a finished volume.
Duplicate detection uses declared volume numbers. Neither setting hides
directory entries.

A fresh outward turn at a boundary enters the next volume at its first
page or the previous volume at its last reading unit, including the last
wide-page slice or the end of a strip. Automatic reading carries its mode,
interval and speed across a successful turn. An explicit directory selection
still uses the saved position of that volume. No end controls or prompts appear.

Preparing the next comic cover does not open a progress session. The reader
keeps the current page until the target is ready and commits each resource's
position independently. The mobile navigation cache stores the ordered
catalog per account and book so missing downloads cannot silently collapse
a known gap. With no saved catalog the local reader uses verified copies.
Subsequent downloads continue to use the account download manager.

### Comic page tools and reading controls

Vertical paging keeps a discrete display unit. Continuous strips use their
own inset and gap. A long-image step uses the shared viewport fraction, and
backwards navigation to a preceding image may target a local progression of
1 before dimensions are known. Clamp the displayed offset to the last visible
screen after measurement. Page tools operate on the selected physical
page. Regular spread layout and page effects preserve archive order.

Tap layouts and source rectangles use the shared examples in
`packages/reader-contracts/fixtures/comic-enhancements-v1.json`. Legacy bookmarks
can contain a normalized source rectangle as `xywh=percent:x,y,width,height` in
`locations.fragments`. Preserve the locator when renaming the bookmark. Closing
its preview returns to the source page. New bookmarks refer to pages. The
contents thumbnails identify bookmarked pages. The slider shows reading
progress.

Auto reading starts only on user action. Wait for the visible page or spread,
pause for failed pages, touch or backgrounding, and stop at the end. A saver
response may already contain the original. Use the delivered variant and
share the original across current-page actions. During rapid paging, give
the current display priority over adjacent preloads, release off-screen
requests and reject stale callbacks. Display corrections affect page pixels
only. Saving and sharing use the original. Cover changes use the existing
resource cover operation after confirmation.

### Recognition and translation

Text selection uses the whole source image, including both sides of a split
page. The selection is temporary and belongs to the recognition sheet.

Web uses locally served Tesseract assets. Android uses ML Kit and iOS uses
Vision. Recognition operates on the selected pixels. Readers can edit and
copy the result. Translation uses the device provider when available. Only
the explicit external translation action opens the selected text in a browser.
The image and recognized text stay out of progress and bookmarks.

### Image-only EPUB and MOBI

The existing ebook entry opens the protected publication. On request, inspect
its reading order for visible text and referenced images. A comic session
borrows the publication and uses its original image resources. Returning to
the ebook releases the comic navigator. No server-side comic rendition or
second download is required.

A picture Locator uses the original spine href, image media type and one-based
physical `locations.position`. Several pictures can share the same href.
`locations.progression` remains the reading line within that image.
`locations.chapterProgression` is the zero-based ordinal within its chapter
divided by the number of images in that chapter. Only the latter value is used
to position the reflowable navigator. Keep the exact picture through initial
layout and reflow until a real navigation occurs. KMP and Web use the cases in
`packages/reader-contracts/fixtures/comic-image-books-v1.json`.

### Archives and offline volumes

Scan, manifest and page requests cover CBZ/ZIP, CBR/RAR and CB7/7z. Nested
archives have a natural page order and a child-volume title separated by
`!/`. The Locator stays `pages/{index}`. A ZIP or RAR password belongs to one
reader opening. Online manifest and page requests send its base64-encoded
UTF-8 bytes in `X-Comic-Password`. Never put it in a URL or the position.
API responses distinguish a missing password from a rejected one. The native
clients open downloaded originals through the same archive core. The iOS build
links the core and registered codecs built from source by CMake. The sample
archives in `packages/reader-contracts/fixtures/comic-containers` are shared
by the service, native archive tests and device readers.

The page endpoint supports `portable=true` for AVIF/HEIC/HEIF display. Page
actions that need original bytes use the unconverted image. A Web offline
copy is opt-in and belongs to the current server, user, authorization epoch,
resource and revision. Stage the manifest and verified images in IndexedDB.
A protected volume stores encrypted bytes. Publish only a complete copy.
The Service Worker caches the reader shell and static assets separately.
Only a prepared shell supports cold startup. Explicit server denials remain
authoritative. After reconnect, the usual Reader v5 queue synchronizes local
changes. Removing a copy leaves progress and bookmarks intact.

## 14. EPUB progress recovery and detail projection

Native EPUB readers start in immersive mode with their control overlays hidden.
The center reading zone, accessibility actions, and keyboard Escape affordance
remain responsible for revealing controls; loading and recovery UI must not
force the controls open.

Local and Reader v5 positions are scoped by book and resource rather than
Publication fingerprint. Startup uses a local pending report before the current
server report. Otherwise the server report restores automatically. Server order
is its monotonic commit revision; client capture time never overrides it.
Navigator initialization and preference reflow emissions are not user progress.

After every successful local progress transaction the Reader publishes the
shared `ReaderProgressPresentationUpdate` contract at application scope. The
event carries the same independently captured presentation stored beside the
opaque Locator. An open Book Detail projection applies a matching
namespace/book/resource update immediately, including overall progress, resource
progress, and chapter state, then refreshes the server representation without
replacing newer local state.
Book Detail also performs a non-blocking refresh whenever it becomes active.
Chapter, page and href state comes directly from presentation. Neither the
backend nor the detail UI derives it from Locator fields.


## 15. Parser authority and failure preservation

The actual format parser/decoder decides whether bytes can be read. Application
prechecks must not reject NUL, strip trailing NUL, sniff PDF/image signatures, or
open an original with another parser merely to predict readability. A zero-byte
original is not above the size limit; the actual parser reports its empty/invalid
result. Storage owns containment, account isolation and atomic publication, not
format parsing. SDK versions follow the approved baseline in section 10; SDK
sources remain unmodified.

Original bytes, in-memory TXT/FB2/MOBI Publications and native preference submission
are preserved. Chapter boundaries and identity follow
[Unified chapter parsing](mobile-reader-architecture.md#统一章节核心); client-specific chapter
rules and reading-order fallbacks are removed for fresh installations. Reflowable reading requires the
verified complete original, but no conversion artifact, persisted unpacked publication,
synthetic chapter or typography validation is permitted.
Authentication and root/path ownership remain their existing capability
responsibilities. XXE/script/network isolation, transport/revision decisions and
Reader budgets come from the generated Reader safety policy and are enforced by
platform adapters with actual rule IDs and failure codes. The Reader error boundary retains stage, source and stable code;
original causes stay internal and never enter user-visible diagnostics. A generic
parser failure does not delete progress/downloads or select Download Center.

HTTP status/code compatibility remains owned by
`packages/reader-contracts/reader-http-error-statuses.json`, consumed by Web and
generated into KMP. Content security semantics are owned by
`reader-safety-policy.json`. Older NUL errors are receive-only compatibility, not rules.

Chapter security decorators consume the generated policy. Verification checks
readable output and absence of dangerous side effects; production code does not
collect rule-event histories solely for conformance reporting. CSP, XML parser flags, scheme handlers, PDFium and
WebView/WKWebView isolation remain implementation mechanisms, not semantic rule
owners. A fixed iOS decoder or SDK limitation remains unaccepted until physical-
device conformance demonstrates the required generated action.

## 原生目录面板

- KMP `ReaderNavigation.kt` 统一解析当前目录项；适配器提供 href、fragment 与 selector，标题和展示百分比不作为选择键。
- Android 用 `ReadiumLocatorMapper` 保留启动和目录目标的锚点，`LazyColumn` 在每次打开后对同一当前项定位一次。
- Android 使用一个 Material3 `BottomSheetScaffold`，紧凑态显示进度与四个 Tab；选择 Tab 后面板内容替换进度，关闭恢复进度。原生状态拥有拖动、停靠和嵌套滚动，测量阶段读取其 offset 保持底部控件位置。
- iOS 使用 `List`／`ScrollViewReader`，等待定位数据就绪后执行一次打开定位，使用原生 medium／large sheet。
- 两端保留原始标题、连续目录行与层级缩进；手动滚动及调整面板高度不会重复居中。

章节生成与键值规则见[统一章节解析](mobile-reader-architecture.md#统一章节核心)，进度和面板边界见[Reader 架构](mobile-reader-architecture.md)。

## 统一章节核心

TXT 解码遵循 `packages/reader-contracts/fixtures/txt-decoding-v2.json`：BOM 选择 UTF-8／UTF-16 容错解码；无 BOM 先严格 UTF-8，失败后 GB18030 容错解码。坏序列输出 `�` 后继续，保留正常文字、NUL 和已有 `�`，不按替换数量或比例拒绝。服务端 Publications 公开 API 同时供正文和有界增量元数据样本使用，样本不决定整份文件是否允许登记。各端不改写原件；FB2 保持严格解码。正常文件的章节身份与进度规则不变。

详情与各端 Reader 从同一原资源经 `packages/reader-core/native/chapters` C99 核心得到章节。核心拥有识别、标题、嵌套、过滤与最终先序身份；Python、Web WASM、原生适配器提供解码 UTF-8、源序 XML 事件或已有 MOBI 导航节点，归档／编码／安全／渲染仍由适配器拥有。TXT 识别标题，EPUB 读 NAV/NCX，FB2 读 section/title，MOBI 用已有 parser；不按渲染位置推断章节或另造通用 parser、过滤器和父级校验。

- chapter-N 为资源内零基最终先序键，数据库行以 resourceId:chapter-N 隔离。分组保留标题和子项但无目标、不计章节；无章节即空目录，reading order 不补造章节。
- TXT 前言可读不算章，正文重复的开头标题列表不重复计数；范围使用核心规范 UTF-8 字节。章节资源 text/chapter-0001.xhtml#heading-000001，每个资源独立从 heading-000001 开始。
- FB2 目标 chapter-node-N 为源 XML 零基起始元素序号，无名父级提升有名子级但保留正文；零散正文保持 fb2/body-B-part-P.xhtml 原位置。核心仅一份源序文本，Web 复用已有事件，不重建边界／段落索引。音频内嵌章节独立于音轨队列，无章节不造章。
- 详情传 chapterKey，Reader 打开原件后在本地核心结果解析；未知键／分组键不静默跳到其他章。presentation.chapter.navigationKey 可为空，详情按投影解析，不读 Locator；引擎不能区分同资源多章时保持未知，不按 reading-order 索引猜测。无旧链接解码、迁移或替代 parser。
- 核心通过 CMake 构建与 CTest 验证；后端加载 ERMAO_CHAPTER_CORE_LIBRARY 或本地构建，Docker 打包共享库。Web 固定 Emscripten 3.1.74，经 build:chapters-wasm/verify:chapters-wasm，产物缺失明确失败；语义变化同步重建消费者。无 Windows SDK 时可用 Zig C 编译同一源码，不新增实现。
- 跨绑定样例为 packages/reader-contracts/fixtures/chapters-v1/manifest.json，验证标题、键、父级、目标、TXT 范围及真实格式适配器；接口检查直接跳转、空目录、分组不可跳与当前章节身份。样例／编译不代替实际平台验收。

## 音频会话

- 四 Tab 共用根级音频会话，唯一全屏入口 audio.now-playing(resourceId, assetId?, location?)。明确开始／继续才播放，冷启动、进程／认证／中断恢复只恢复暂停。收起、返回、切 Tab 不释放引擎，Reader 打开时音频继续且隐藏 mini player，回 Shell 恢复。新 bootstrap 和 engine source 均成功才提交资源切换，失败保留旧会话。
- 全屏层级：收起／标题／更多 → 封面 → 书名／音轨／章节 → 时间轴与已播／剩余时长 → 上一章、后退15秒、播放／暂停、前进30秒、下一章 → 倍速／章节／睡眠／查看作品。无波形、旋转封面、装饰渐变和持续动画。停止先保存进度再清理引擎／会话／mini player，无确认；系统 Stop 仅暂停并保存。
- Compact mini player 与 Tab 共用底部容器，有封面、标题／章节、轻量进度、播放／暂停和展开，无关闭按钮。首个未提交 loading 不显示，主控暂不可用；buffering 保留时间轴，可暂停但不重复 load；可恢复错误提供重试，codec 错误不转码，重新认证先暂停保存且成功不自动播放，同步 pending 不阻断播放，ended 固定结尾并允许重播。
- 章节／音轨 Sheet 选择后保持展开并更新位置；倍速 Menu 为 0.75/1/1.25/1.5/1.75/2/2.5/3。睡眠 Sheet 为关闭、15/30/45/60分钟、本章／本音轨结束；无章节时本章等于音轨，计时器进程死亡不恢复。
- 本地媒体匹配 serverIdentity/userId/authzVersion/bookId/resourceId/assetId、completed 和原始长度。缺失／损坏／身份不符停在暂停或重试，不自动重下载、不伪装在线播放成功；安全、DRM、codec 错误不回退其他 parser 或转码。网络失败仅有精确匹配完整工件时可切本地。
- 可访问顺序为标题、身份、章节、时间轴、主控、次级；按钮随状态命名，缓冲单独播报不抢焦点，seek 提供当前／总时长及调整动作，边界章节禁用。大字体允许换行，Reduced Motion 无装饰动画；后台、锁屏、通知、恢复与设备运行单独验收。

## Web/backend import-only quota (policy v5)

Web and backend enforce the 2 GiB per-file quota only for newly imported sources through `IMPORT.SOURCE_MAX_BYTES`. Existing resources remain readable, and document/resource byte counts, archive ratios/expanded sizes, structural counts and manifest sizes do not gate their parsers. Android/iOS retain their existing quotas and generated consumer obligations. Cache retention, range/chunk transport, PDF canvas scaling, authorization and content defenses remain operational; backend snapshots larger than the retention budget are used within leases and released after the final lease. Runtime engine allocation failures are still real failures, not policy quota rejections.
