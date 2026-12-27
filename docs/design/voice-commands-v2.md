# Voice commands v2: technical implementation plan

**Implements:** "v2 proposal: local voice command interpreter" in [`docs/prd/assistant-add-expense.md`](../prd/assistant-add-expense.md). Product rules, thresholds, and the reasoning behind them live in the PRD. This document covers how the code changes. If the two disagree, the PRD wins; fix this document.

**Baseline:** PR #1 head `26dc750` (v1 voice expense entry with the toolbar inset fix).

## 1. Scope

| Phase | Outcome | Pull request(s) |
| --- | --- | --- |
| 1a | Natural expense phrasing works; explanations instead of silent empty forms. | PR-A interpreter core, PR-B wiring |
| 1b | Spelling-tolerant suggestion chips; backfill from alternate transcripts. | PR-C |
| 2 | Odometer undo and live cards, then the odometer voice command with router and chooser. | PR-D odometer foundations, PR-E router and odometer voice |

Each pull request is independently shippable and leaves all tests green.

## 2. Today's implementation

```
MainActivity.launchRecognition()          EXTRA_MAX_RESULTS = 1, draftId = UUID
  └─ recognizeSpeech callback             first EXTRA_RESULTS string only
       └─ AddExpenseActivity.voiceIntent(draftId, text)
            └─ VoiceExpenseEditor          loads cars + categories (combine flows)
                 ├─ VoiceExpenseDraft.resolve(text, cars, categories)   once (`initialized`)
                 │    └─ VoiceExpenseParser.parse(text)                 template grammar
                 └─ save() → ExpenseRepository.addVoice(expense)        Room transaction, idempotent on draftId
```

| File | Role today |
| --- | --- |
| `ui/MainActivity.kt` | Mic action, first-use explanation, recognizer launch, `pendingVoiceId` saved state. |
| `ui/AddExpenseActivity.kt` | `voiceIntent()` and voice-mode extras `voiceCreate` / `voiceDraftId` / `voiceText`. |
| `ui/VoiceExpenseEditor.kt` | Voice review: selectors, saved state, one-time prefill, Save, navigation. |
| `util/VoiceExpenseParser.kt` | Template parser plus amount grammar (`parseNumericAmount`, word amounts). |
| `util/VoiceExpenseDraft.kt` | Exact car/category matching, segmentation agreement. |
| `repo/Repositories.kt` | `ExpenseRepository.addVoice` (aggregate budget, idempotency); `OdometerRepository` (add, latest, total only). |
| `data/dao/OdometerLogDao.kt` | Insert, update, delete (unused), observe, latest-by-time, `MAX−MIN` distance. |
| `ui/CarDetailActivity.kt:106-131` | Reads the latest reading and total distance **once**. Totals and cost-per-unit are already flows over `@DatabaseView`s. |

All paths are under `app/src/main/java/com/kdh/carculator/`.

## 3. Target architecture

```
MainActivity (router, Phase 2)                         VoiceCatalog.load()  ← repositories
  hypotheses[≤5] ──► VoiceInterpreter.interpret(hypotheses, catalog) : Interpretation
                       │  1 normalize  → Tokens
                       │  2 match      → entity candidates (cars, categories) + overlap rule
                       │  3 claim      → Tags (distance → volume → never-money → money)
                       │  4 cues       → evidence per IntentSpec, negatives, notices
                       │  5 route      → Route
                       │  6 fill       → VoiceCommand with Slot<T> fields
                       ▼
     Route.Intent(ADD_EXPENSE) ──► AddExpenseActivity  (VoiceExpenseEditor)
     Route.Intent(ADD_ODOMETER) ─► AddOdometerActivity (VoiceOdometerEditor)
     Route.Choose / Unsupported ─► dialog in MainActivity
```

In Phase 1a there is no router. `VoiceExpenseEditor` calls the interpreter with a catalog built from the lists it already loads, and acts on the route itself (section 6).

### Package layout: `com.kdh.carculator.voice`

All of it is pure Kotlin except `VoiceCatalog.load`, and all of it is host-testable.

| File | Contents |
| --- | --- |
| `Tokens.kt` | `Token(raw, norm, start, end)`, `VoiceNormalizer.tokenize(text)`. |
| `Lexicon.kt` | Car markers, closed set, cue words, negative verbs, efficiency words, temporal words, units, currency markers, category synonyms keyed by system ID. All lowercase constants in one place. |
| `NumberGrammar.kt` | Exact numbers: digits with grouping, English words (moved from `VoiceExpenseParser`), digit+scale (`5 thousand`, `1.5 lakh`), `5k`. Returns `NumberMatch(value: BigDecimal, tokenCount)`. |
| `EntityMatcher.kt` | Car and category candidates over token windows; registration joining; overlap rule. |
| `Tagger.kt` | Claim order producing `List<Tag>`. |
| `Model.kt` | `Tag`, `TagKind`, `Slot<T>`, `Tier`, `VoiceCommand`, `Route`, `Notice`, `Interpretation`, `VoiceTrace`. |
| `IntentSpec.kt` | Interface plus `AddExpenseSpec` and `AddOdometerSpec`. In 1a, `AddOdometerSpec` only reports evidence. |
| `VoiceInterpreter.kt` | Orchestrates steps 1–6; chooses the base hypothesis and, from 1b, backfill. |
| `VoiceCatalog.kt` | `VoiceCatalog` data class, plus `suspend fun load(context)` (Phase 2). |
| `VoiceDistance.kt` | Exact distance conversion (Phase 2). |
| `OdometerPlausibility.kt` | Pure plausibility verdict (Phase 2). |

`util/VoiceExpenseParser` keeps `MAX_TRANSCRIPT_LENGTH` and `parseNumericAmount`. The editor's amount field still uses them for typed edits, and they delegate to `NumberGrammar`. The template `parse()` is deleted in PR-B once its tests have moved. `util/VoiceExpenseDraft.resolve` stays as a thin adapter returning only resolved values, so the preserved `VoiceExpenseDraftTest` cases keep running unchanged.

## 4. Core types

```kotlin
data class Token(val raw: String, val norm: String, val start: Int, val end: Int)

enum class TagKind { CAR, CATEGORY, MONEY, DISTANCE, VOLUME, NUMBER, CURRENCY_OTHER, CUE, NEGATIVE_CUE, TEMPORAL }
data class Tag(val kind: TagKind, val first: Int, val last: Int, val value: Any?)   // token index range

sealed interface Slot<out T> {
    data class Resolved<T>(val value: T, val tag: Tag) : Slot<T>
    data class Suggested<T>(val value: T, val tag: Tag, val reason: SuggestReason) : Slot<T>
    data class Conflict<T>(val values: List<T>) : Slot<T>
    object Unresolved : Slot<Nothing>
}

enum class Tier { NONE, STRONG }
enum class IntentId { ADD_EXPENSE, ADD_ODOMETER_READING }

sealed interface VoiceCommand {
    data class AddExpense(val car: Slot<String>, val amountMinor: Slot<Long>, val category: Slot<String>) : VoiceCommand
    data class AddOdometerReading(val car: Slot<String>, val distance: Slot<SpokenDistance>) : VoiceCommand
}
data class SpokenDistance(val value: BigDecimal, val unit: DistanceUnit, val unitSpoken: Boolean)

interface IntentSpec {
    val id: IntentId
    fun evidence(tags: List<Tag>): Tier
    fun fill(tags: List<Tag>, tokens: List<Token>, catalog: VoiceCatalog): VoiceCommand
}

sealed interface Route {
    data class Intent(val id: IntentId) : Route
    data class Choose(val candidates: List<IntentId>) : Route
    data class Unsupported(val reason: UnsupportedReason) : Route   // EDIT_OR_QUERY, INCOME, FUEL_EFFICIENCY, MULTI_COMMAND, NOTHING_FOUND
}

enum class Notice { DATE_SET_TO_NOW, DISTANCE_NOT_SAVED, ODOMETER_COMING_SOON }

data class Interpretation(
    val route: Route,
    val command: VoiceCommand?,        // filled for Intent, and for Choose once the user picks
    val baseHypothesis: Int,           // always 0 in 1a
    val notices: Set<Notice>,
    val trace: VoiceTrace              // debug panel only; never logged
)

data class VoiceCatalog(
    val cars: List<Car>,                          // non-archived
    val archivedCars: List<Car>,                  // suppress suggestions on exact archived match
    val categories: List<ExpenseCategory>,        // active
    val deletedCategoryIds: Set<String>,
    val distanceUnit: DistanceUnit,
    val odometer: Map<String, OdometerBounds>     // Phase 2: highest reading + date, initial
)
```

`VoiceCommand` is sealed, so every `when` over commands and routes is checked for exhaustiveness. Adding an intent means adding a subtype, which makes the compiler point at each place that must handle it.

## 5. Interpreter algorithms

### 5.1 Normalize and tokenize (`VoiceNormalizer`)
1. Reject input longer than `MAX_TRANSCRIPT_LENGTH` (1,024).
2. Apply NFKC (`java.text.Normalizer`). Map every char where `Character.isSpaceChar || isWhitespace` to `' '`, and collapse runs of spaces.
3. Split on spaces. For each token, `norm` is the lowercase (`Locale.ROOT`) form with leading and trailing punctuation stripped, except:
   - a `.` inside digits, and `,` between digit groups;
   - `₹` attached to digits, which is split into its own currency token;
   - `-` inside a token, which is kept (registrations), with a second form without it for matching.
4. A single trailing `. ! ?` on the last token is dropped.
5. A leading `please` is dropped before cue checks; matching still sees it.

### 5.2 Entity candidates (`EntityMatcher`)
- **Windows:** for each start index, try windows up to `maxNameTokens` (the longest car or category name in tokens, capped at 8). Compare the joined `norm` of the window with each name's normalized form. `&` and `and` are treated as equal.
- **Registrations:** compare the window joined with no separators against the registration with spaces and hyphens removed. This handles "KA 05 NC 9392".
- **Last four digits:** a single 4-digit token that equals the last 4 characters of a registration becomes a `LAST4` candidate. It is never resolved on its own.
- **Categories:** exact active name first. Then synonyms from `Lexicon.categorySynonyms[systemId]`, used only if that system category is active and no active user category has the same normalized name.
- **Overlap rule:**
  - A car candidate overlapping a category candidate marks both fields `Conflict`.
  - Among same-kind overlaps, the longest window wins.
  - Equal windows naming different records give `Conflict`.
- **Cost:** O(tokens × maxNameTokens × records). For realistic data (under 20 cars and 30 categories, under 40 tokens) this is microseconds.

### 5.3 Claim order (`Tagger`)
Later steps see only unclaimed tokens.

1. Entity candidates from 5.2 claim their spans.
2. **DISTANCE:**
   - `NumberGrammar` match followed by a distance unit token.
   - Or a match within 2 tokens after an odometer cue, allowing one of `at/is/to/of/now` between them. The unit is then the catalog's.
   - Value as `BigDecimal`, no conversion yet.
3. **VOLUME:** number followed by `litre/liter/litres/liters/l`.
4. **Never money** (mark as `NUMBER` with a reason for the trace):
   - a number immediately after a CAR span;
   - a number equal to any `LAST4` candidate.
5. **MONEY:**
   - A number adjacent to an INR marker (before or after). Two markers on one number, or a non-INR currency word anywhere, makes the amount `Conflict` or `Unresolved` per the PRD.
   - Otherwise, the remaining bare numbers. Exactly one becomes the money candidate; more than one gives `Conflict`.
6. **CUE, NEGATIVE_CUE, TEMPORAL** from `Lexicon` over unclaimed tokens only.
   - Negative verbs count only at sentence start.
   - `refund`, `received`, `got back` count anywhere.
   - `update … to <number>` is negative only when the object token is not an odometer cue word.
   - A second `add` or `update` outside claimed spans gives `MULTI_COMMAND`.
   - First-position `at`, `ad`, `and` before a number is rewritten to `add`.

### 5.4 Evidence and route (`VoiceInterpreter`)

| Intent | STRONG when |
| --- | --- |
| `AddExpenseSpec` | Currency-marked MONEY, or a CATEGORY tag, or a CUE in {spent, paid, cost, expense, bill}. |
| `AddOdometerSpec` | A DISTANCE tag, unless the efficiency rule applies: kmpl/km-per-litre/per litre/average present, or "mileage" is the only odometer cue with a value under 1,000 and no odometer/reading word. In that case the request is `Unsupported(FUEL_EFFICIENCY)`. |

Route rules, in order:
1. A NEGATIVE_CUE or multi-command → `Unsupported`.
2. No tags at all → `Unsupported(NOTHING_FOUND)`.
3. Exactly one intent STRONG → `Intent`.
4. Both STRONG, with MONEY, CATEGORY and DISTANCE present → `Intent(ADD_EXPENSE)` plus `Notice.DISTANCE_NOT_SAVED`.
5. Otherwise → `Choose(listOf(ADD_EXPENSE, ADD_ODOMETER_READING))`.

**Phase 1a mapping** (there is no router and the odometer intent isn't available yet):
- `Intent(ADD_ODOMETER_READING)` → the expense screen with no prefill and `ODOMETER_COMING_SOON`.
- `Choose` → the expense screen, with resolved car and category prefilled, and a bare number only as a chip.
- `Unsupported` → the expense screen, with no prefill and the reason banner. v1 behavior 4 allows this.

### 5.5 Fill (`IntentSpec.fill`)
- **Car:**
  - `Resolved` for a registration match.
  - `Resolved` for a name match whose previous tokens are a car marker (`for`, `for my`, `for the`, `of`, `car`) and whose next token is end-of-sentence, a `Lexicon.closedSet` word, or currency-marked money.
  - `Suggested(MARKERLESS or FOLLOWED_BY_WORD)` otherwise.
  - `LAST4` with exactly one car → `Suggested(LAST4)`.
  - An exact archived-car match → `Unresolved` with no suggestions.
- **Amount:** `Resolved` from the single MONEY tag; `Conflict` or `Unresolved` otherwise. After `Choose`, a bare number becomes `Suggested(BARE_NUMBER)`.
- **Category:** `Resolved` from a single CATEGORY tag; `Conflict` if several differ.
- **Distance (Phase 2):** `Resolved` from a single DISTANCE tag. The value is converted only at review, by `VoiceDistance`.
- **Notices:** a TEMPORAL tag adds `DATE_SET_TO_NOW`.

### 5.6 Hypotheses
- **1a:** interpret `hypotheses[0]` only. The trace records the other hypotheses for the debug panel.
- **1b:** compute the base command from hypothesis 0. For each `Unresolved` field, take the value from the alternates, only if:
  - every alternate where that field is `Resolved` has the same value;
  - each of those alternates agrees with the base on every field the base resolved;
  - the field is not money or distance, or the base contains no number token.
  The result is `Suggested(BACKFILL, hypothesisIndex)`.

## 6. Phase 1a: changes by file (PR-A, PR-B)

**PR-A: interpreter core (no UI change)**
- Add the `voice` package files from section 3, except `VoiceDistance`, `OdometerPlausibility` and `VoiceCatalog.load`.
- Move number parsing into `NumberGrammar` and add digit+scale and `5k`. `VoiceExpenseParser.parseNumericAmount` delegates to `NumberGrammar` for typed digits only. The edit field still rejects words, currency markers and scales, per v1 behavior 9.
- Turn `VoiceExpenseDraft.resolve` into an adapter over `VoiceInterpreter` that returns resolved values only.
- Add the corpus and unit tests (section 10).

**PR-B: wiring**
- `ui/MainActivity.kt`:
  - `EXTRA_MAX_RESULTS = 5`.
  - The callback reads the whole `EXTRA_RESULTS` list, drops blank and overlong entries, and keeps at most 5.
  - The result is rejected if hypothesis 0 is blank or overlong (unchanged rule).
  - Pass the list to `AddExpenseActivity.voiceIntent(context, draftId, hypotheses: ArrayList<String>)` (new extra `voiceHypotheses`; keep `voiceText` = hypothesis 0 for compatibility).
  - The prompt string stays the expense example. The second example arrives with Phase 2.
- `ui/AddExpenseActivity.kt`: read `voiceHypotheses` and fall back to `listOf(voiceText)`.
- `ui/VoiceExpenseEditor.kt`:
  - Take `hypotheses: List<String>`.
  - On the first emission with `!initialized`, build `VoiceCatalog` from the loaded lists (unit from `SettingsRepository`; no odometer data), call `VoiceInterpreter.interpret`, and apply only `Resolved` values (existing behavior).
  - Render chips and banners from the same interpretation on every load. Chips never change a field until tapped; tapping a car chip selects that car and an amount chip fills the amount.
  - Saved state adds `chipsDismissed`. Restoring recomputes chips from the hypotheses and never reapplies fields.
  - `tvVoiceStatus` text depends on route and notices: review, couldn't understand plus examples, odometer coming soon, distance not saved, date set to now.
- `res/layout/activity_add_expense.xml`: in `voiceFields`, add:
  - `cgVoiceSuggestions` (Material `ChipGroup`);
  - `voiceDebug` (`MaterialSwitch` "Show interpretation", `tvVoiceDebug`, `btnCopyTranscript`), shown only when `R.bool.voice_debug_tools` is true.
- `res/values/bools.xml`: `voice_debug_tools=false`. `src/debug/res/values/bools.xml`: `true`. BuildConfig generation is off in this project, so a resource flag is used instead.
- **Copy transcript:** `ClipData` with `ClipDescription.EXTRA_IS_SENSITIVE` in its extras. The button is hidden below API 33. The app never reads the clipboard.
- `res/values/voice_strings.xml`: new strings for each banner, chip and the debug controls.
- **Privacy check:** no `Log.*` of transcript, trace or hypotheses anywhere. A unit test greps sources (section 10).

## 7. Phase 1b (PR-C)
- **`EntityMatcher` fuzzy suggestions:**
  - Damerau-Levenshtein distance ≤ 1 against car names of at least 5 characters, on whole windows only.
  - The result is always `Suggested(FUZZY)` and never resolves.
  - No suggestion if an exact match exists anywhere, or if two cars are within distance 1.
- Backfill from alternate hypotheses as in 5.6. The review shows which hypothesis supplied each value.
- **Held-out harness:** `VoiceHeldOutTest` reads an optional file whose path comes from the `voice.heldout` system property. Gradle forwards it from `-Pvoice.heldout=`. The file stays outside the repo. Without the property, `Assume` skips the test. The test reports coverage and fails on any wrong value.

## 8. Phase 2

### PR-D: odometer foundations (manual paths change on purpose)
- **`OdometerLogDao`:**
  - `getById(id)`.
  - `getHighestForCar(carId)` (`ORDER BY readingMeters DESC, readingAtEpochMs DESC LIMIT 1`).
  - `observeLatestForCar(carId): Flow<OdometerLog?>`.
  - `observeTotalDistanceMeters(carId): Flow<Long?>`.
- **`OdometerRepository`:** `getById`, `delete`, `observeLatest`, `observeTotalDistance`, `highest`.
- **`ui/CarDetailActivity.kt`:**
  - Replace the one-time `odoRepo.latest` and `totalDistanceMeters` reads (lines 112 and 121) with collectors on the new flows. Cost-per-unit already refreshes, because it reads `@DatabaseView`s backed by `odometer_log`.
  - Add a history entry point on the Mileage card (`ibOdometerHistory`).
- **New `ui/OdometerHistoryActivity.kt`** (non-exported) with `activity_odometer_history.xml` and `item_odometer_row.xml`:
  - A RecyclerView of readings, newest first, each showing value, date and source label.
  - Delete with a confirmation dialog.
  - The reading whose note equals `AddCarActivity.INITIAL_NOTE` (extract the existing literal "Initial odometer at creation") is labelled **Initial**. Its delete confirmation explains that the Mileage card will change.
  - No edit action.
- **`voice/VoiceDistance.kt`:** `toMetersExact(value: BigDecimal, unit): Long?`. It multiplies by 1000 or 1609.344, rounds half-up to whole meters, uses `longValueExact()`, and returns null above `MAX_METERS = 2_000_000_000` (2,000,000 km) or on overflow. Manual callers keep `Formatters.toMetersFromUnit`.
- **`voice/OdometerPlausibility.kt`:** `check(readingMeters, nowMs, highest: OdometerLog?, car: Car): Verdict`. The verdict is `OK`, or `NeedsConfirmation(reasons)` with reasons `BELOW_HIGHEST`, `BELOW_INITIAL`, `DAILY_JUMP` or `TEN_X`.
  - The reference is the highest reading. Without one, it is `initialOdometerMeters`, dated by the acquisition date and falling back to the creation date.
  - `DAILY_JUMP` triggers when the increase is over 1,500 km × max(1, whole days since the reference).
  - `TEN_X` triggers when the reading is at least 10× the reference.

### PR-E: router and odometer voice
- **`voice/VoiceCatalog.load(context)`:** cars (all, split into active and archived), categories (active and deleted IDs), settings unit, and `OdometerBounds` per active car via `highest`.
- **`ui/MainActivity.kt`** becomes the router:
  - Saved state: `voiceDraftId`, `voiceHypotheses`, `voiceRoute` (as a string), `voiceChooserOpen`.
  - On a result: store the hypotheses, load the catalog in `lifecycleScope`, interpret, then:
    - `Intent` → start the destination and clear the voice state;
    - `Choose` → show a MaterialAlertDialog with the two actions, plus Cancel;
    - `Unsupported` → show the explanation dialog with "Enter manually".
  - On recreation with saved hypotheses and no completed navigation, re-run the interpretation, which is deterministic, and re-show the chooser. The result is never consumed twice.
- **`ui/AddOdometerActivity.kt`:** add `voiceIntent(context, draftId, hypotheses)` and voice mode backed by a new `VoiceOdometerEditor`, mirroring `VoiceExpenseEditor`:
  - car spinner with an unselected state;
  - reading field;
  - spoken-unit and converted-value lines;
  - "Highest reading: X on <date>";
  - `cbConfirmImplausible`, which resets when the reading, unit or car changes;
  - chips and banners;
  - saved state and an `initialized` one-time prefill.
- `res/layout/activity_add_odometer.xml`: add a `voiceFields` block with those views. Manual mode stays visually unchanged.
- **`OdometerRepository.addVoice(log, confirmed)`** runs in `db.withTransaction`:
  1. If `getById(log.id)` finds a row, return it.
  2. Check that the car exists and isn't archived.
  3. Recompute `OdometerPlausibility.check` against the current highest reading.
  4. If the reading needs confirmation and `confirmed` is false, throw `VoiceOdometerSaveException(NEEDS_CONFIRMATION, reasons)`.
  5. Insert with `ABORT`.
  The log's `id` is the draftId, `readingAtEpochMs` is fixed at draft creation, and `source` is `"VOICE"`. On success, navigate to `CarDetailActivity` the same way the expense flow does.
- **Prompt:** two examples (expense, odometer), and the action label becomes "Add by voice".

## 9. UI components summary

| Component | Where | Phase |
| --- | --- | --- |
| Suggestion chips (car, amount; later fuzzy and backfill) | Expense voice screen, odometer voice screen | 1a / 1b / 2 |
| Status banner per route or notice | Both voice screens | 1a |
| Debug interpretation panel and copy button | Both voice screens, debug resource flag | 1a |
| Action chooser dialog | MainActivity | 2 |
| Unsupported explanation dialog | MainActivity | 2 (1a uses the banner) |
| Odometer history with delete | New activity from the Mileage card | 2 |
| Plausibility confirmation checkbox | Odometer voice screen | 2 |

Every new control gets a content description, a touch target of at least 48 dp, and resource strings, consistent with v1.

## 10. Testing

### Host unit tests (pure)

| Test | Covers |
| --- | --- |
| `VoiceNormalizerTest` | NFKC, no-break spaces, punctuation rules, `₹` splitting, trailing terminator, leading "please". |
| `NumberGrammarTest` | Moved v1 amount cases plus digit+scale, `5k`, distance values, exact `Long` bounds. |
| `EntityMatcherTest` | Names, registrations (spaced and hyphenated), last-4, `&`/and, synonyms by system ID, user-name priority, deleted categories, overlap rule. |
| `TaggerTest` | Claim order: distance before money, never-money cases, conflicts, cue rules incl. negatives, multi-command, first-position at/ad/and. |
| `VoiceInterpreterTest` | Route table, Phase 1a mapping, notices, hypothesis handling. |
| `VoiceCorpusTest` | Parameterized over `VoiceCorpus.kt`, a Kotlin DSL in test sources, so no JSON dependency is needed. Each case has a fixture, hypotheses, an expected route and per-field outcomes. It fails on any wrong value or wrong auto-route, and prints chooser and unresolved rates. |
| `NoTranscriptLoggingTest` | Scans `app/src/main/java/**/voice/**` and the voice editors for `Log.` calls that take transcript, hypothesis or trace values. |
| `VoiceDistanceTest`, `OdometerPlausibilityTest` | Phase 2 conversions, caps, every verdict reason, reference-date fallbacks. |

**Corpus seeds:** every example and edge case listed in the PRD's evaluation gate, plus generated variants (articles, at/ad/and, has/as, currency forms, punctuation, no-break spaces) produced by a small generator in the test.

### Robolectric (`@Config(sdk = [35, 36])`, as existing)
- `MainActivityTest`:
  - Update for 5 hypotheses, bounding and filtering, and the new extra.
  - Phase 2: route to each destination, chooser shown and restored after recreation, unsupported dialog, no replay.
- `AddExpenseActivityTest`:
  - Chips never change fields until tapped, and tapping applies them.
  - Banners per route.
  - Restore never reapplies.
  - The debug panel is hidden until toggled.
  - Copy marks the clip sensitive.
  - Odometer-coming-soon and unsupported banners show no prefill.
- `AddOdometerActivityTest` (new, Phase 2): voice prefill, unit lines, confirmation reset, Save navigation, Back discards, manual mode unchanged.
- `OdometerHistoryActivityTest` (new): delete with confirmation, Initial label and warning, and the car page's cards refresh after delete.

### Real Room
- `OdometerLogDaoTest`: `getById`, `getHighestForCar`, both new flows.
- `VoiceOdometerSaveTest` (new):
  - idempotent retry;
  - gate re-checked in the transaction, including a competing manual reading inserted between review and Save;
  - archived car rejected;
  - a confirmed implausible reading saves.
- `VoiceExpenseSaveTest`: unchanged; it must stay green.

### Intentional test changes
- **Reversed:** `VoiceExpenseParserTest` "5 thousand" (`:33`, now valid in speech) and the unstructured "Please just put 5000 fuel Etios" (`:39`). Both move into the corpus with their new expected outcomes. The typed amount field still rejects "5 thousand".
- **Preserved:** `VoiceExpenseDraftTest` near-miss "Etio" (`:27`), "Fuel for Etios" overlap (`:40-43`), and the two-command case (`:44-45`).

### Commands
```bash
JAVA_HOME=<JDK 21> ./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.voice.*" --tests "com.kdh.carculator.util.VoiceExpense*Test"
JAVA_HOME=<JDK 21> ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:bundleRelease
./gradlew :app:testDebugUnitTest --tests "*VoiceHeldOutTest" -Pvoice.heldout=/path/outside/repo/transcripts.txt   # 1b gate
```

### Device checks
- **Each PR:** emulator run on API 35. Results injected by the stub recognizer are labelled as result-handling only.
- **Phone:** the requester's script on the OnePlus CE3 Lite (Android 15) using the side-by-side debug build (`com.kdh.carculator.debug`).
  - The script includes both originally failing phrases.
  - From PR-E, it adds the odometer lines.
  - It confirms whether Google returns more than one hypothesis.

## 11. Delivery plan

| PR | Content | Depends on | Rough size |
| --- | --- | --- | --- |
| PR-A | `voice` package core, `NumberGrammar` move, `VoiceExpenseDraft` adapter, corpus and unit tests | — | 1.5 days |
| PR-B | MainActivity 5 hypotheses, editor wiring, chips and banners, debug panel and copy, strings, Robolectric updates | PR-A | 1.5 days |
| PR-C | Fuzzy chips, backfill, held-out harness | PR-B and at least 20 real transcripts | 1 day |
| PR-D | Odometer DAO/repo, live cards, history with delete, `VoiceDistance`, `OdometerPlausibility` | — (can run in parallel with PR-A/B) | 1.5 days |
| PR-E | `VoiceCatalog.load`, router and chooser, odometer voice mode and Save, prompt update | PR-B, PR-D | 2 days |

**Definition of done** for each PR:
- The PRD rules it implements are covered by tests.
- The full unit suite, lint (0 errors), debug and release builds pass on JDK 21.
- An emulator check is done.
- The phone script lines for that phase pass, or are listed as not yet run.
- The PR description names any intentional test reversals.

## 12. Risks and open questions

| Item | Handling |
| --- | --- |
| Google may return only one hypothesis on the phone | 1a doesn't depend on alternates. Measure in the phone script; 1b backfill stays dormant if there is only one. |
| ASR formats not yet seen (e.g. "Rs.5000", "5,000/-") | Collect with the debug copy button and add to the corpus; the normalizer is the only place to change. |
| Recall loss from strict car rules ("add 5000 for Etios fuel" gives a chip) | Accepted in the PRD. The corpus reports the chip rate so it can be revisited with evidence. |
| Debug-variant package suffix (`.debug`) | Committed: debug builds install as `com.kdh.carculator.debug` beside the existing app, so phone checks never touch real data. |
| `EXTRA_BIASING_STRINGS` with a fixed command vocabulary | Not planned. Needs a separate requester decision (PRD "Privacy"). |
| PRD v2 approval | Accepted for implementation on 11 December 2026. Phases 1a and 2 are implemented together; 1b waits for real transcripts. |

## 13. As built (Phases 1a and 2, 11 December 2026)

Phases 1a and 2 shipped together, so the Phase 1a mapping in section 5.4 (odometer and unsupported speech opening the expense screen) is not used. The router handles every route. Differences from the plan above:

| Plan | As built | Why |
| --- | --- | --- |
| `Notice.ODOMETER_COMING_SOON` | Not added. | The odometer intent shipped in the same change. |
| `IntentSpec.fill(tags, tokens, catalog)` | `fill(analysis, bare: BareNumber)`. `Tagger` produces one `Analysis` with every slot; specs pick from it. | One pass computes the car, category, money and distance outcomes once. |
| A bare number after `Choose` becomes a chip | `BareNumber.PREFILL` when the router sent the request straight to that action, `CHIP` when the user picked it in the chooser, `IGNORE` otherwise. | A bare number must never prefill, or show as a chip, for an action the router didn't choose. |
| `VoiceCatalog.odometer: Map<String, OdometerBounds>` | Not in the catalog. The odometer screen loads the chosen car's highest reading, and the Save transaction loads it again. | The interpreter doesn't use it, and a reading per car change keeps the reference current. |
| `Token(raw, norm, start, end)` | `Token(raw, norm)`. | Nothing reads the character offsets. |
| History entry point on the Mileage card | A "History" text button on the latest-odometer line above the cards (screen-reader label "Odometer history"). | A second icon in the Mileage card wrapped its label onto two lines. |
| Unsupported dialog's manual-entry button | Opens the expense voice screen with nothing prefilled and the reason as a banner. | Manual expense entry otherwise needs a car page; this form has a car selector. |
| `DISTANCE_NOT_SAVED` button | "Add as odometer reading" queues a separate odometer draft (its own draft ID) that opens after the expense is saved or cancelled. System Back counts as Cancel (v1 behavior 11), so it opens the queued draft too; with the navigation drawer open, Back only closes the drawer. | PRD rule 8: one record per draft, never the expense's odometer field. |
| `OdometerRepository.addVoice(log, confirmed)` with a yes/no `confirmed` | `addVoice(log, confirmed: Set<OdometerPlausibility.Reason>)`: the reasons shown when the user ticked the box. The Save transaction blocks any reason outside that set. The screen then clears the tick and shows the new reasons. | A tick for one reason must not cover a reason the user never saw, such as a reading added meanwhile making the value lower than the highest. |
| A single remaining bare number is the amount (5.3, step 5) | A bare 19xx/20xx number (4 digits, with or without a comma) straight after `for`, `in` or `of` gives `Slot.Suggested(amount, SuggestReason.YEAR)`: a chip after a direct route and after the chooser alike. Known limitation: a year in any other position still prefills when it is the only bare number ("insurance 2024 for Etios 15000"). | Requester decision, 11 December 2026 (PRD interpretation rule 3, money). "fuel 2000 for Etios" stays a prefill. |
| Fuel-efficiency rule | `Unsupported(FUEL_EFFICIENCY)` when efficiency words or the mileage rule appear with a distance, or without expense evidence. "Paid 2000 for fuel at 18 kmpl" stays an expense. | The rule applies to odometer requests; an expense isn't blocked by an efficiency word. |

**Extra grammar covered by the corpus:** "fifteen hundred" / "twenty five hundred", digit + `hundred`, `lakhs` / `crores`, `5,000/-`, units or currency glued to digits (`45000km`, `5000₹`, `Rs.5000`), and registration endings spoken with a grouping comma (`1,234` is never money, like `1234`).

**Evidence:**
- **Corpus:** 83 cases and 6,300 generated variants, with 0 wrong values and 0 wrong routes. The chooser rate is 4 of 83 cases.
- **Full suite:** 251 unit tests after the PR #1 review fixes (203 when first built), lint with 0 errors, and debug and release builds on JDK 21.
- **Emulator (API 35, stub recognizer, debug package only), result handling only:**
  - the phone's failing phrase prefills;
  - an odometer reading saves once;
  - the history delete refreshes the cards;
  - the plausibility gate blocks a same-day 4,50,000 km reading;
  - the chooser survives rotation;
  - the unsupported dialog appears.

## 14. Quick wins (27 December 2026)

The interpreter, review screens, and listening screen were revised so natural speech no longer prefills a truncated amount, a date, or the wrong car. The full rules, examples, and trade-offs are in [`voice-command-quick-wins.md`](voice-command-quick-wins.md). Summary of the rule changes:

- Number grammar accepts `and` after a scale, mixed `2 thousand 500`, decimal scales, `a thousand`, `half a lakh`, spaced `5 k`, `lac`, rupees+paise, digit-by-digit odometer readings, and `.5`. An unfinished numeric, arithmetic, or unit-price phrase leaves the amount blank.
- Dates and times are claimed before amounts and applied to the draft.
- Distinctive car names resolve in natural positions; one active car is selected when none is named; fuzzy names are chips; archived last-four digits do not swallow amounts. Common-word names such as City keep the marker safeguard.
- Negation and edit/query verbs are detected anywhere in the sentence.
- Voice drafts use the currency from Settings.
- Review screens can re-parse an edited transcript or speak again; unsupported dialogs show the transcript and **Try again**.

**Added after the plan: the listening screen.** The requester asked for a **Done** button instead of the system dialog's stop-at-pause. `VoiceCaptureActivity` runs `SpeechRecognizer` and keeps each pause-separated utterance as a segment. It restarts listening until **Done**, and returns `EXTRA_RESULTS` in the system dialog's shape (`VoiceCaptureActivity.combine`). `MainActivity` opens it when a recognition service is visible. It falls back to the system dialog when there is no service, or when the screen returns `RESULT_USE_PROVIDER` because microphone access was denied. The rules are in the PRD section "Listening screen".
