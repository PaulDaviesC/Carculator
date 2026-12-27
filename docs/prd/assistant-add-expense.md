# In-app voice commands (expenses, odometer readings)

## Summary and approval status

Add a microphone action inside Carculator. The user opens the app, taps the action, speaks one expense, reviews an editable form, and taps **Save**. Use Android speech recognition for transcription and local deterministic parsing for expense fields. Support the requester's OnePlus CE3 Lite on Android 15 without AppFunctions or a Gemini connection.

**v1 status: approved and implemented.** On 10 December 2026, the requester approved checker-converged revision [`4da09062`](https://github.com/PaulDaviesC/Carculator/blob/4da09062e4c3ef40e33088eff449254bc87e459e/docs/prd/assistant-add-expense.md). The chosen **"Add a microphone inside Carculator"** workflow replaces the earlier assistant-originated entry requirement. Approval and independent document review do not establish runtime, device, or safe-upgrade validation.

**Quick wins, 27 December 2026:** spoken amounts, dates, car matching, negation, review UX, and Settings currency were revised so natural phrases no longer prefill a truncated value. Details: [`docs/design/voice-command-quick-wins.md`](../design/voice-command-quick-wins.md). Where this PRD still says dates stay at now, INR is hardcoded, a sole car is never inferred, or car names resolve only after a closed-set tail, the quick-wins document is the current rule.

**v2 status: Phases 1a and 2 implemented; phone check pending.** On 11 December 2026 the requester confirmed the v2 design and asked for Phase 2 to be implemented. Phase 1a was implemented with it as its prerequisite. The corpus gate, unit, Robolectric and real-Room tests pass, and an emulator run with a stub recognizer covered each route. The requester's phone script has not been run yet. Phase 1b waits for real transcripts. Later the same day the requester chose Carculator's own listening screen with a **Done** button, accepting a microphone permission (see "Listening screen"). Implementation details that differ from the plan are listed in `docs/design/voice-commands-v2.md`, section 13. The section "v2 proposal: local voice command interpreter" replaces v1's fixed sentence templates with a local interpreter. The interpreter first decides the action (add an expense now; add an odometer reading next; more later), then extracts that action's fields. It came out of a three-round maker-checker review with two independent checkers. Where v2 changes a v1 rule, v2 now applies. The table "Changes to approved v1 rules" lists every v1 rule that v2 would change.

## v2 proposal: local voice command interpreter

### Why

- On 10 December 2026, real speech on the requester's phone opened an empty draft.
  - Example: "Add 5,000 as a cost of fuel for the car Etios" filled nothing. The single word "a" broke v1's template, so the valid amount was lost too.
  - Google also mishears words: "add" was transcribed as "at" on the test emulator.
  - The review screen showed the same generic text whether or not anything was understood.
- The requester wants voice to cover more than expenses. The first addition is updating a car's odometer ("update mileage at 45,000 kilometer"). In Carculator the **Mileage** card's edit action adds an odometer reading, so "mileage" means the odometer here.
- The design must be local, English-only, and extensible:
  1. Decide the intended action.
  2. Extract that action's data from the user's own cars and categories.

### Decision

- Use a deterministic, on-device interpreter. It:
  - tags typed spans in the transcript against the user's own data;
  - decides the action from evidence tiers;
  - fills that action's fields;
  - opens the action's private review screen with explicit **Save**.
- It favours precision over recall. When unsure, it leaves a field empty, offers a one-tap suggestion, or asks which action. It never guesses.
- It adds no ML runtime, LLM SDK, network call, permission, or schema change.
- If intents later multiply and overlap, a pure-Kotlin naive Bayes or logistic-regression scorer can replace the tier rules behind the same interface. It would be trained offline on the test corpus, with its weights checked in.

| Alternative | Why not |
| --- | --- |
| Keep v1 templates | Precise but brittle; failed on the phone. |
| On-device ML classifier (LiteRT/MediaPipe) | It solves the easy part, picking between a few intents. The fields depend on each user's own cars and categories, which a model cannot learn. Its training data would come from the same templates, and it adds a runtime dependency. |
| Gemini Nano (ML Kit GenAI/AICore) | Limited to flagship devices as far as known, not this phone. v1 excludes LLM SDKs. |
| Bundled small LLM (e.g. Gemma) | Hundreds of MB, slow on mid-range phones, nondeterministic, hard to test. |
| Cloud LLM | Credentials, cost, and transcripts leave the device. |

### Architecture and extension contract

- **Router (`MainActivity`):**
  - Receives up to 5 recognizer hypotheses (`EXTRA_MAX_RESULTS = 5`).
  - Loads a one-shot `VoiceCatalog` snapshot: non-archived cars, active categories, distance unit, and each car's highest and initial odometer reading.
  - Calls the pure `VoiceInterpreter.interpret(hypotheses, catalog)`.
  - Then routes to one intent, shows an action chooser, or explains that the request is unsupported.
- **Router saved state:** draftId, the bounded hypotheses (at most 5 × 1,024 characters), the computed route, and whether the chooser is open with its candidates.
  - The hypotheses are kept in `onSaveInstanceState` only, never in preferences or the database.
  - The result is consumed once. Rotation or process death restores the chooser or completes navigation; it never re-launches or re-routes.
- **Destination:** the private explicit Intent carries draftId, intentId and the hypotheses. The destination's voice mode runs its fill once (the existing `initialized` pattern). The draftId is bound to that intent and is reused as the saved record's primary key.
- **Types** (new `com.kdh.carculator.voice` package):

  | Type | Shape |
  | --- | --- |
  | `VoiceCommand` | Sealed interface: `AddExpense`, `AddOdometerReading`. |
  | `IntentSpec` | `evidence(tags): Tier` (`NONE` or `STRONG`) and `fill(tags, catalog): VoiceCommand`. |
  | `Slot<T>` | `Resolved`, `Suggested`, `Conflict`, or `Unresolved`, with the source span. |
  | `Tag` | Kinds: CAR, CATEGORY, MONEY, DISTANCE, VOLUME, NUMBER, CURRENCY_OTHER, CUE, NEGATIVE_CUE, TEMPORAL. |
- **Adding an intent requires:** a new `VoiceCommand` subtype, an `IntentSpec`, any new tag kind, a destination voice mode with a saved-state editor and a transactional Save that is idempotent on draftId, and corpus cases.
- **Out of scope for voice:** edit, delete, and query intents need their own PRD.

### Interpretation rules

1. **Normalize**
   - Apply NFKC.
   - Turn every Unicode space, including no-break space, into one ASCII space.
   - Compare without case differences.
   - Strip punctuation except inside numbers, registrations, and saved names.
   - Treat `&` as `and` when matching names.
   - Allow a leading "please".
   - Keep the 1,024-character transcript bound.
2. **Collect entity candidates**
   - **Cars:** exact whole-name matches on non-archived cars, and registrations with spaces/hyphens removed (including spaced speech such as "KA 05 NC 9392"). Match on the raw words, so a car named "Add car" is still found.
   - **Categories:** exact active-category names, then a synonym lexicon keyed by stable system IDs. `SYSTEM:FUEL` covers petrol, diesel, cng, refuel; `SYSTEM:SERVICE` covers servicing, oil change; `SYSTEM:TOLLS` covers toll, fastag; `SYSTEM:CLEANING` covers wash, car wash; `SYSTEM:TAX` covers road tax.
     - Words with more than one meaning are excluded: premium, fill, filling, meter.
     - A user category whose name exactly equals a synonym wins over the synonym.
     - Synonyms of deleted categories do nothing.
   - **Overlaps:** a car candidate overlapping a category candidate leaves both fields unresolved, as in v1. "Fuel for Etios" as a saved category stays ambiguous. Among overlapping matches of the same kind, the longest exact match wins. Two different records with the same match stay unresolved.
3. **Claim numbers in this order**
   1. **Distance:** a number with a distance unit (km, kms, kilometre/kilometer, miles), or a number following an odometer cue (odometer, mileage, reading, meter reading). At most one of `at/is/to/of/now` may sit between cue and number. Without a spoken unit, the app's distance unit is used.
   2. **Volume:** a number with litre/liter/l.
   3. **Never money:**
      - a number equal to the last 4 digits of any car's registration (the car is suggested only if exactly one car matches);
      - a bare number immediately after a car match ("fuel for XUV 700" when the car is "XUV");
      - any claimed distance or volume.
   4. **Money:** a number with an adjacent INR marker (₹, rs, rs., rupee(s), inr), otherwise a single remaining bare number.
      - Accepted forms: v1's digit and English-word rules, plus `5k` and digit+scale (`5 thousand`, `1.5 lakh`), all exact and with at most 2 decimals. Distances accept the same digit+scale forms.
      - A non-INR currency word anywhere (dollars, bucks, usd, euro) leaves the amount unresolved.
      - More than one remaining money candidate gives a conflict, and the amount stays unresolved.
      - **Years (requester decision, 11 December 2026):** a bare number written as 19xx or 20xx (4 digits, with or without a grouping comma) straight after "for", "in" or "of" is never prefilled as the amount. It becomes a one-tap amount chip instead: "add insurance for 2025 for Etios" fills Etios and Insurance and offers INR 2,025.00 as a chip.
        - Unchanged: other positions ("fuel 2000 for Etios" still prefills INR 2,000.00), numbers with an INR marker ("for ₹2025"), numbers outside 1900–2099, forms that are not 4 digits ("for 2k"), and distances ("odometer of 2024" is still a reading).
        - Known limitation, accepted: a year elsewhere still prefills when it is the only remaining bare number. "insurance 2024 for Etios 15000" prefills INR 2,024.00, because 15000 follows the car name and is never money.
4. **Cues** are read only from tokens not claimed by an entity, so command words inside saved names do nothing.
   - **Expense, STRONG:** currency-marked money, a category match, or spent/paid/cost/expense/bill.
   - **Odometer, STRONG:** a claimed distance.
   - **Neutral:** add, update, for, and car matches. Both actions need a car.
   - **Unsupported:**
     - an edit/delete/query verb at the start of the sentence (edit, change, delete, remove, undo, correct, cancel, "how much", "what is", "show");
     - refund, received, or "got back" anywhere;
     - "update … to <number>" whose object is an expense or category word;
     - a second `add` or `update` command word outside claimed spans. One sentence makes at most one record, so `VoiceExpenseDraftTest`'s two-command case stays all-unresolved.
     - "Oil change", "tyre change", and "update odometer to 45,000 km" are not unsupported. "Oil change" is a Service synonym. "Tyre change" has no synonym, so without other expense evidence it goes to the chooser (in Phase 1a: the expense voice screen, as in the route table).
   - **Fuel efficiency:** an odometer request becomes unsupported when the sentence has kmpl, km/l, km per litre, per litre, or average. It also does when "mileage" is the only odometer cue and the value is under 1,000 without "odometer"/"reading" ("mileage is 18 km").
   - **Misheard "add":** a first word "at", "ad" or "and" before an amount counts as "add", but only in first position.
   - **Temporal words** (yesterday, last week, on <date>) are flagged. The date stays now, and the review shows "Date set to now — check".
5. **Route**

   | Evidence | Outcome |
   | --- | --- |
   | Exactly one action STRONG | Route to that action. |
   | Both STRONG, with money, a category and a distance | Add expense, with "Heard 45,000 km — not saved. Add as odometer reading?" |
   | Both STRONG otherwise, or neither STRONG but something tagged | Show the chooser. A bare number then appears only as a suggestion chip, not as a prefilled value. Phase 1a has no chooser: these cases open the expense voice screen with resolved car and category prefilled, and a bare number only as a chip. |
   | Unsupported, or nothing tagged | No draft. Show "Couldn't understand that. Try: …" with one example per action and a manual-entry button. |

6. **Fill fields**
   - One candidate: resolved. Two different values: conflict (unresolved, with a message). None: unresolved.
   - **Car:**
     - **Resolved** for an exact full registration match.
     - **Resolved** for an exact name only when a car marker (`for`, `for my`, `for the`, `of`, `car`) introduces it, and the next token is the end of the sentence, a word from the closed set below, or currency-marked money. Being last in the sentence is not enough. A category match or any other word right after the car name does not qualify.
     - **Suggested** otherwise: the selector stays empty and a one-tap chip appears, e.g. "Did you mean Etios · KA01AB1234?".
     - An archived car that matches exactly suppresses suggestions. Two matching cars stay unresolved.
   - **Closed set:** a, an, the, my, car, please, just, only, thanks, thank, you, for, of, as, to, at, on, in, and, is, now, cost, expense, spent, paid, add, update, odometer, reading, mileage, and temporal words.
   - **Examples:**
     - "paid 300 parking in the city", "300 for city parking", and "300 for city toll" show a chip, not the car City, even when Parking is a saved category.
     - "add 5000 for Etios fuel" also shows a chip. This is a deliberate recall cost.
     - "Add 5,000 as a cost of fuel for the car Etios" resolves Etios, INR 5,000.00 and Fuel.
7. **Alternative hypotheses**
   - The top hypothesis is always the base.
   - **Phase 1a:** alternates appear only in the debug panel.
   - **Phase 1b:** an alternate may fill a field the top left empty, only if:
     - every alternate containing that field agrees on its value;
     - those alternates agree with the top on every field the top resolved;
     - money or distance is never taken from an alternate when the top contains any number.
   - Backfilled values are chips, and the review shows which hypothesis supplied them.
   - Whether Google returns more than one result on the requester's phone is unverified. If it doesn't, this rule stays dormant.
8. **Compound speech**
   - One sentence never saves two records.
   - The expense's optional odometer field is never filled from speech. v1 behavior 9 stands: that field is raw meters and feeds no distance view.
   - A heard distance produces the notice above. Its button opens a separate odometer draft after the expense draft is closed.

### Odometer reading intent and its safety prerequisites (Phase 2)

1. **Undo before voice odometer ships.**
   - Add a delete-only odometer history list to the car page, with no editing of readings. The unique (carId, readingAtEpochMs) index makes timestamp edits collide.
   - The reading written when a car is created is labelled "Initial". Deleting it requires a confirmation that explains the Mileage card will change.
   - The latest-reading and Mileage cards collect the odometer `Flow`, so a delete refreshes them immediately.
   - Expose `OdometerRepository.delete` and `getById`.
2. **Exact conversion, voice only.** A new `VoiceDistance.toMetersExact()` uses `BigDecimal` with `longValueExact` and a cap of 2,000,000 km; out-of-range values are unresolved. Manual entry, car creation, and CSV import keep `Formatters.toMetersFromUnit` unchanged.
3. **Plausibility gate.** It compares against the car's highest reading and `initialOdometerMeters`, not the newest reading by time.
   - **Blocked until the user explicitly confirms:**
     - a reading below the highest or initial reading;
     - an increase over 1,500 km × max(1, days since the reference);
     - a reading at least 10× the reference.
   - **Reference:** the highest reading and its date. With no readings, use `initialOdometerMeters`, dated by the car's acquisition date, or by its creation date if that is missing. With neither, only the cap applies.
   - Examples needing confirmation:
     - a misheard 4,50,000 km on the same day as a 45,000 km reading (per-day rule);
     - 4,50,000 km a year after a 5,000 km reading (10× rule).
   - The confirmation resets when the reading, unit, or car changes.
   - The gate runs again inside the Save transaction.
   - The review shows the current highest reading and its date, the spoken value with its unit, and the converted value in the app's unit. Miles mode shows both units.
4. **Idempotent Save.**
   - `OdometerLog.id` is the draftId. The transaction checks `getById` first.
   - `readingAtEpochMs` is fixed when the draft is created.
   - `source = "VOICE"`, inserted with `ABORT`.
5. The screen is titled "Odometer reading", while still accepting "mileage" as a cue.

### Privacy

- No transcript or hypothesis is logged in any build, persisted, or sent anywhere.
- The debug "why" panel (tiers, tags, fields, alternates) is on-screen and in memory, behind an opt-in toggle, in debug builds only.
- A debug-only **Copy transcript** button is the owner's explicit action for collecting real phrasing.
  - It marks the clip sensitive (`ClipDescription.EXTRA_IS_SENSITIVE`) and is hidden below API 33.
  - Copied transcripts stay outside the repository until real car names and registrations are replaced with fixtures.
- The app never reads the clipboard and never gives the recognizer bias lists. A fixed command vocabulary through `EXTRA_BIASING_STRINGS` (API 33+, no user data) would need a separate requester decision.

### Listening screen

**Requester decision, 11 December 2026.** On the phone, the system speech dialog ended the recording at the first pause, so longer requests were cut off. The requester chose Carculator's own listening screen with a **Done** button. That means Carculator now asks for microphone permission.

1. **Opening:** after the first-use explanation, **Add by voice** opens a dialog-style listening screen over Home, if the phone has a speech service. The screen shows:
   - the words as they are heard;
   - a sound-level indicator;
   - **Cancel** and **Done**.
2. **Listening:** the screen uses `SpeechRecognizer`, the phone's speech service (usually Google), with `en-IN`, 5 results and partial results.
   - The service still ends each utterance at a pause. The screen keeps each utterance as a segment and starts listening again straight away, until the user taps **Done**.
   - **Done** lets the service finish the words in progress. After 2.5 seconds without them, the screen keeps the partial words instead.
3. **Pausing:** listening pauses rather than ending silently when:
   - the user leaves the screen;
   - 4 listening rounds in a row hear nothing;
   - a network or service error occurs.

   A paused screen shows the reason, **Keep talking**, and **Done** (enabled once something has been heard). It never restarts recording by itself, including after the screen is recreated. After 60 seconds, listening ends as if the user tapped **Done**. The display stays on while the screen is open.
4. **Result:** the result has the system dialog's shape, so Home routes it unchanged.
   - Hypotheses come best first. Each joins the segments; hypothesis *i* uses each segment's *i*-th alternate where there is one.
   - At most 5 hypotheses, each within 1,024 characters. Speech beyond the limit ends listening with what fits.
5. **Permission:** Carculator declares `RECORD_AUDIO`, the optional `android.hardware.microphone` feature, and a `<queries>` entry for `android.speech.RecognitionService`. Nothing broader is added.
   - Android asks once, from the listening screen.
   - If the user denies it, or the phone has no speech service, Home opens the system speech dialog instead (the v1 behavior). A message explains that the dialog stops at pauses.
6. **Privacy:** audio goes only to the speech service. Carculator receives text, stores no audio and logs nothing. The first-use explanation is reworded and shown once more under a new preference key.

### Evaluation gate

- **Corpus:** each case carries:
  - a database fixture, with cars that have digits in their names or registrations and cars named after common words (City, Venue, Swift), and categories including user-created and deleted ones;
  - its hypotheses;
  - the expected route;
  - each field's expected outcome: a value, a suggestion, or unresolved.
  One parameterized host test runs every case.
- **Generated noisy variants:**
  - articles, "the/my car"
  - at/ad/and for "add", has for "as"
  - ₹/Rs./rupees, 5k, 5 thousand, 1.5 lakh, fifteen hundred
  - punctuation and no-break spaces
- **Required edge cases:**
  - registrations spoken with spaces, and by their last 4 digits; two cars sharing those last 4 digits
  - XUV 700, Alto 800, i20; years; litres
  - kmpl/average; "mileage is 18 km"; "mileage 18"; "odometer 45000"; "mileage 45,000"; "update odometer to 45,000 km"; "500 km trip"; "1.2 lakh km"
  - oil change, tyre change
  - bucks/dollars; refund; edit/delete/query phrasing
  - two actions in one sentence; temporal words
  - "paid 300 parking in the city", "300 for city parking" and "300 for city toll" with a saved Parking category, "add 5000 for Etios fuel"
  - "add 5000 for my Etios car"
  - a same-day odometer reading of 4,50,000 km after 45,000 km; 4,50,000 km a year after 5,000 km
- **Gate:** 0 wrong prefilled values per field and 0 wrong auto-routed actions across the corpus. Chooser and unresolved rates are reported.
- **Phase 1b only:** a coverage floor of at least 80% of fields resolved or correctly suggested, on at least 20 held-out real transcripts collected with the copy button. These are never used for tuning.
- **Phone check:** the requester reads a fixed script and records each line's displayed transcript and outcome by hand, redacting real names and registrations.
- **Test changes:**
  - Reversed on purpose: `VoiceExpenseParserTest` ("5 thousand" becomes valid; unstructured phrasing such as "put 5000 fuel Etios" may now prefill).
  - Preserved: `VoiceExpenseDraftTest`'s rejection of the near-miss "Etio", its overlapping "Fuel for Etios" ambiguity, and its two-command case.

### Phasing

| Phase | Scope | Ships when |
| --- | --- | --- |
| 1a — fixes today's phone failure | Interpreter as the single-intent case: normalization, entity candidates and overlap rule, claim order, synonyms, cues, failure explanation, debug panel and copy button, 5 hypotheses requested but used only in the debug panel, corpus. There is no router yet. Unsupported and odometer phrasing open the existing expense voice screen with nothing prefilled and an explanation banner, as v1 behavior 4 allows. For odometer phrasing the banner reads "Odometer by voice is coming soon — add the reading from the car page". The compound-speech notice shows "Heard 45,000 km — not saved" without an odometer button. The no-draft outcome and the chooser arrive with the Phase 2 router. | Corpus gate, existing tests plus the listed reversals, and both of the requester's failing phrases fill car, amount and category on the phone. |
| 1b | Fuzzy name suggestions (one edit for names of at least 5 characters, shown as a chip, never selected). Alternate-hypothesis backfill. No phonetic matching unless real transcripts show a need. | At least 20 held-out real transcripts meet the 80% floor with 0 wrong values. |
| 2 | Odometer history with delete and live cards; exact voice conversion; router and chooser; odometer voice mode with the plausibility gate and idempotent Save. | Real-Room tests for the gate, idempotency and delete refresh; a phone check of the odometer script. |
| 3 (optional) | Offline-trained pure-Kotlin scorer if intents grow. | Separate approval. |

### Changes to approved v1 rules

| v1 location | v2 change |
| --- | --- |
| Summary ("speaks one expense"); behaviors 1 and 3 | The action becomes **Add by voice**. The prompt shows one example per supported action. |
| Behavior 4; Bounded parsing contract (sentence structure) | Replaced by "Interpretation rules". "Do not add an unrestricted fallback…" and "unknown words are not ignorable filler" no longer apply. Claim order, overlap ambiguity, conflicts, and the car-marker rule bound the interpretation instead. The one-command-per-sentence rule is kept as an unsupported cue. |
| Behavior 5 | Exact matching stays. Fuzzy spellings such as `Ethios` are chips only and never auto-select. A sole active car may be selected when none is named. See the quick-wins document. |
| Behavior 7; Amount structure | Adds digit+scale amounts, `5k`, `and` after a scale, mixed remainders, decimal scales, `lac`, paise, and `.5`. An unfinished phrase leaves the amount blank. Exact `BigDecimal`, at most 2 decimals, `Long` bound, no rounding. |
| Behavior 9 | The optional odometer field stays empty; a heard distance shows a notice. Spoken dates and times are applied to the draft date. |
| Behaviors 10–12 | Apply per action. Each destination has explicit Save, draft identity, no replay, and a transactional idempotent write. |
| Capture rules 1 and 5 | `EXTRA_MAX_RESULTS = 5`. The top hypothesis stays the base. Alternates are used only under alternative-hypothesis rule 7, from Phase 1b. |
| Capture rule 6 | The router launches the selected action's private destination with draftId, intentId and the hypotheses. |
| Draft resolution 1 | Parsing moves into the `voice` package. `VoiceExpenseParser`'s amount rules are reused. |
| Draft resolution 3 | Hypotheses may live in saved instance state. The debug-only copy button described under "Privacy" is allowed. Everything else is unchanged. |
| Current app and change locations | Adds: `voice` package, `MainActivity` router and chooser, `AddOdometerActivity` voice mode, odometer history UI on `CarDetailActivity`, and `OdometerRepository.delete/getById`. |
| Decisions and alternatives: Parsing; Currency and matching | Voice drafts use the currency from Settings. Spoken dates are applied. No automatic creation of cars or categories. |
| Out of scope | Voice odometer readings move into scope (Phase 2). Edit, delete and query commands stay unsupported, but they are detected anywhere in the sentence. Multiple records per sentence, non-English parsing, and automatic creation of cars or categories stay out. |
| Validation criteria | Add the evaluation gate, the odometer real-Room checks, and the phone script above. |
| Behavior 2; capture rule 2; Decisions: Recognition API | Superseded by "Listening screen". Carculator runs its own `SpeechRecognizer` screen and holds `RECORD_AUDIO`; the system dialog becomes the fallback. |
| Validation: Existing behavior and build (manifest check) | The merged manifest adds exactly `RECORD_AUDIO`, the optional microphone feature, the recognition-service query and the private `VoiceCaptureActivity`. There is no network, foreground-service or exported-component change. |
| Validation: Actual speech on the user's phone | Add these checks: a request with a pause in the middle, **Done** mid-sentence, leaving the screen while listening, and denying then allowing microphone access. |

### Review record

- A maker draft was reviewed by two independent checkers, one on approach and architecture and one on safety, data and PRD fit, for three rounds.
- **Round 1:** one approval with changes and one rejection. Findings:
  - a wrong odometer reading could not be undone;
  - selecting an alternate hypothesis could import a wrong amount;
  - filling the expense's raw-meter odometer field from speech;
  - unbounded number claims (registrations, car names with digits, litres);
  - fuzzy car selection.
- **Round 2:** both approved with changes. They asked for:
  - narrower negative cues ("oil change", "update odometer to");
  - distance claimed before money;
  - the car-marker rule;
  - a separate exact voice conversion;
  - delete refreshing the cards;
  - router saved state;
  - privacy amendments.
- **Round 3:** both checkers approved with changes, and those changes are applied:
  - a category word after a car name no longer resolves the car;
  - the odometer jump gate scales with elapsed days, with a one-day minimum;
  - Phase 1a shows explanations in the existing expense voice screen;
  - "oil change" maps to Service.
- **PRD fidelity check:** a checker compared this text with the converged design. It restored:
  - the 10× odometer check alongside the per-day rule, with its reference date;
  - the one-command-per-sentence rule;
  - Phase 1a behaviour for the cases that later go to the chooser.
- Document review does not verify runtime, device, or speech behavior.

## v1 specification (approved, implemented)

The sections below are the approved v1 specification. Where the v2 proposal changes them, "Changes to approved v1 rules" above lists the change.

## Product behavior

1. Put an **Add expense by voice** microphone action in the Home screen toolbar (`MainActivity`). Keep the existing Add car action and manual expense navigation. Give the microphone an accessible label, a touch target of at least 48 dp, and an overflow entry when toolbar space is insufficient. Do not start listening at app launch or resume.
2. On a tap, launch the installed speech-recognition activity in English (`en-IN`). The microphone button is inside Carculator; the recording prompt belongs to the recognition provider and can appear in a separate activity. Explain before the first launch that the provider may process speech online. Require a **Continue** tap or let the user cancel; remember this explanation locally. This is not Gemini invocation or a promise of offline recognition.
3. Accept the example **"Please add rupees 5000 as cost of fuel for Etios"**. After transcription, open one new, unsaved voice draft. With one matching active Etios and Fuel category, prefill that car, `5000.00`, INR, Fuel, and the current local date/time. Show the recognized text, car name and registration, currency, amount, category, date, and **Save**.
4. Follow the bounded English grammar below, not unrestricted natural-language understanding. Display example wording in the recognition prompt and an explanation when parsing fails. A nonempty but unsupported sentence opens a draft with unresolved fields so the user can complete it manually. Do not fabricate a successful parse or report that an expense was saved.
5. Match saved English car names and category names as whole values, ignoring case and trimming/collapsing whitespace. Also match car registrations after removing spaces and hyphens. Deduplicate name/registration matches by car ID. Select a car only if exactly one nonarchived car matches; otherwise require a choice. Never infer a car from the last screen, a substring, approximate spelling, or there being only one car.
6. Give the voice draft car and category selectors genuine unselected states. Show name plus registration for car choices. Exclude archived cars and deleted categories. Missing, unknown, or duplicate normalized names remain unresolved with a correction message; never select the first list item as a fallback. Preserve independently valid fields.
7. Validate INR amounts without rounding. Accept positive digit amounts with at most two decimal places and valid Indian or western comma grouping, and the defined English number words. Reject zero, negatives, exponent notation, malformed grouping, fractions of a paise, and amounts exceeding signed `Long` minor units. Require correction instead of rounding, overflowing, or taking the first of several amounts. A representable amount can prefill a draft, but Save also requires aggregate headroom for the selected car.
8. Use INR even if the app's display preference differs, show INR prominently, and do not change that preference. Accept omitted currency or one `INR`, `rupee`, `rupees`, `Rs`, `Rs.`, or `₹` marker next to the amount. An explicit unsupported, conflicting, or unrecognized currency expression leaves the amount blank; do not strip it and relabel the number as INR. No currency conversion.
9. The user can change car, amount, category, date, vendor, notes, and optional odometer. Use the same exact numeric validation for edits to a voice draft; the amount field accepts digits, not spoken-number words or currency markers, and shows a decimal-keyboard hint. Do not extract dates or optional fields from speech; initialize vendor, notes, odometer, and attachment empty. Do not copy the transcript into expense notes.
10. Disable **Save** until an existing nonarchived car, active category, and valid amount are selected and initial loading is complete. Show an actionable empty state when no eligible cars or categories exist. Do not create a car/category automatically. A missing recognizer, permission denial, recognition/network error, cancellation, or empty result creates no draft or expense and leaves manual entry usable.
11. **Cancel**, Back, and leaving an unsaved form through the drawer discard it without writing. **Save** writes one expense, then opens that car's existing detail screen with the saved expense visible in its list. Disable duplicate Save taps while saving; keep the draft and an error on a failed write. Revalidate records and aggregate headroom at Save. If an insert exceeds the safe aggregate budget, write nothing, retain every edit, and explain that the amount exceeds the safe total for this car and must be reduced or assigned to the correct car. A deletion or archival race must not cause a crash or a write against a now-ineligible selection.
12. Preserve draft identity, date, selected IDs, field edits, and recognition text through rotation and Android saved-state restoration. Never reapply recognized fields on resume or list emissions. After a write commits, restoring or retrying that draft must not insert again or overwrite its saved expense. A fresh microphone tap after returning Home starts a different draft; identical legitimate expenses remain allowed.

## Bounded parsing contract

### Sentence structure

- Trim outer whitespace, collapse internal whitespace, compare command words without case differences, and allow one final sentence terminator (`.`, `!`, or `?`). Do not remove punctuation inside saved names/registrations or numeric grouping.
- Recognize these complete templates: `[please] add <money> as cost of <category> for <car>` and `[please] add <money> as <category> cost for <car>`. Square brackets mean optional text; angle brackets are slots. The first template is the requester's example.
- Allow the final `for <car>` clause to be omitted; the car then stays unselected. Allow an empty amount or category slot in an otherwise recognizable template; that field stays unresolved. Do not add an unrestricted fallback that searches for any number and any known name.
- A money slot has one amount and zero or one adjacent currency marker, before or after the amount. Parse all of it; unknown words are not ignorable filler. For example, `dollars 5000` is not an INR amount. Multiple currency markers or multiple amounts require correction.
- Do not choose the first or last `for` blindly when saved names contain command words. Consider the possible complete template segmentations. If one includes a car clause and another treats that whole suffix as the category, discard the no-car interpretation only when its category has no exact eligible match and a car-clause interpretation has an exact eligible category match. Thus `fuel for Etios` resolves normally when Fuel exists, but a saved category named Fuel for Etios makes the interpretation ambiguous. If more than one interpretation remains, leave the affected fields unresolved; resolve a field only when the interpretations agree. With no reliable structure, leave all fields unresolved. A second `add` command outside a saved entity name is unsupported; do not split or execute multi-expense requests.
- Bound a transcript to 1,024 UTF-16 code units and each car/category slot to 200. Reject an overlong transcript before parsing; do not truncate it into a different command. An overlong slot becomes unresolved. Use bounded parsing rather than unbounded regex backtracking.

### Amount structure

- Numeric input is unsigned ASCII digits, optionally comma-grouped, followed by an optional dot and one or two digits. Accept plain `5000`, `5,000`, `1,00,000`, and `5000.50`; reject `5,00`, `1e3`, signs, and more than two fractional digits. Permit at most 64 characters in a numeric amount.
- English integer groups cover zero through nineteen, the tens twenty through ninety with an optional unit, and one through nine followed by `hundred` with an optional remainder. Permit `and` only between a hundred and its remainder. Normalize a hyphen between number words to a space, not inside entity names.
- Larger word amounts combine nonzero groups from 1 through 999 with singular scales `thousand`, `lakh`, `million`, `crore`, `billion`, or `trillion` in strictly decreasing numeric order, followed by an optional unscaled group. Do not accept a repeated/ascending scale, an omitted group before a scale, or arbitrary digit/word mixtures. `five thousand` and `one lakh twenty thousand` are supported; `a few thousand` is not.
- A word amount can end with `point` and one or two digit words (`zero` through `nine`), such as `five thousand point five zero`. Paise clauses, fractional phrases, and other number grammars require manual correction. A complete zero amount is invalid.
- Convert accepted amounts with `BigDecimal`, multiply by 100, and use an exact `Long` conversion. The largest representable individual draft amount is `92233720368547758.07` INR; `.08` at that magnitude overflows. This is not an unconditional Save guarantee: the transaction's aggregate-headroom check below can reject a smaller representable amount. Do not use the existing rounding `Formatters.majorToMinorCurrency()` for voice drafts.

## Technical design

### Current app and change locations

- `app/src/main/java/com/kdh/carculator/ui/MainActivity.kt:26` owns the Home car list. It currently has no voice launcher or options-menu handler; wire the new action, do not assume `menu_main.xml` is already inflated.
- `app/src/main/res/menu/menu_main.xml` and `app/src/main/res/values/strings.xml` are the toolbar/string extension points. Add a microphone vector and resource-based labels, examples, explanations, and errors. Preserve the shared toolbar/drawer in `app/src/main/java/com/kdh/carculator/ui/BaseDrawerActivity.kt`.
- `app/src/main/java/com/kdh/carculator/ui/AddExpenseActivity.kt:41` currently finishes without `carId`; line 127 starts its Save handler. Add an explicit internal voice-create mode that does not require an initially selected car. Do not route this mode through `expenseId`, Update, or Delete.
- `app/src/main/res/layout/activity_add_expense.xml` supplies the existing review/save UI. Add a voice-only transcript/status area and car selector. Add the voice-only unselected category row without changing manual create/edit defaults.
- `app/src/main/java/com/kdh/carculator/repo/Repositories.kt` holds all repositories. Under the same package root, `data/dao/CarDao.kt:27` already lists cars; `ExpenseCategoryDao` exposes active categories and ID lookup. Expose the existing data needed by the voice resolver through these repositories.
- Under `app/src/main/java/com/kdh/carculator/`, `data/entity/Expense.kt` uses a UUID primary key and `Long` minor units. `ExpenseDao.insert()` uses `ABORT`, not replace. `Car.archivedAtEpochMs` and `ExpenseCategory.isDeleted` define voice eligibility.
- Integer `SUM(amountMinor)` in `data/KdhDatabase.kt:134,143` supplies car/category totals and cost-per-unit views; `data/dao/ExpenseDao.kt:79` also computes monthly totals. `ui/CarDetailActivity.kt:126` consumes totals without catching aggregate failures. An individually valid near-limit expense can overflow those sums; voice Save must prevent that insert, not commit first and fail during navigation.
- Keep XML/ViewBinding, activities, Room, coroutines, and Robolectric/Truth. Do not introduce Compose, a DI framework, an LLM SDK, a backend, or a new persistence schema.

### Capture and result boundary

1. Use `RecognizerIntent.ACTION_RECOGNIZE_SPEECH` with `LANGUAGE_MODEL_FREE_FORM`, `EXTRA_LANGUAGE = "en-IN"`, a localized example prompt, and `EXTRA_MAX_RESULTS = 1`. Use the AndroidX Activity Result API already available through `activity-ktx:1.9.2`. Register the launcher unconditionally in a stable order on every activity creation.
2. Launch only after a user tap and the first-use explanation. Store that acknowledgement in a small private preference, not a Room migration. The provider controls recording UI and its own permissions. Add no Carculator `RECORD_AUDIO`, `INTERNET`, foreground microphone service, or broad package-visibility permission. Do not claim that provider processing is on-device or free.
3. Start the recognition intent and handle `ActivityNotFoundException` and `SecurityException`. This avoids a package-visibility-dependent preflight query. Never hardcode a Google package or assume that Gemini being installed means this intent is available. Explain failure and keep the existing manual path; do not send the user into account enrollment.
4. Permit only one pending capture per Home instance. Create and save its draft UUID before launch; retain pending/consumed state separately from the Activity Result registration. Disable repeated microphone taps while pending. Recreating Home must not start another recording automatically.
5. Accept only `RESULT_OK` with a nonempty first `EXTRA_RESULTS` string within the transcript bound. Do not select a different hypothesis because it happens to match a car. Handle null/malformed results without crashing. On cancellation, failure, or rejection, clear the pending capture, re-enable the action, and do not open a form. Ignore callbacks without a pending capture.
6. Consume a valid result once and build a new explicit Intent to the existing private `AddExpenseActivity`. Pass only voice-create mode, the bounded text, and the retained draft UUID. Do not forward provider extras, flags, URI grants, `carId`, or `expenseId`. Returning from the editor or rotating Home must not replay a consumed result into a second form.
7. Keep `AddExpenseActivity` non-exported. Add no new exported component, share/deep-link filter, AppFunction, assistant capability, PendingIntent handoff, or external save/edit/delete action. Do not parse arbitrary launcher extras as voice input.

### Draft resolution and persistence

1. Add pure `VoiceExpenseParser` and `VoiceExpenseDraft` validation/resolution helpers in `com.kdh.carculator.util`. Separate sentence/amount parsing from database-backed entity matching so the grammar has deterministic host tests.
2. Resolve against current nonarchived cars and active categories after those lists and settings load. Apply initial prefill once. On restoration, saved field values and selected IDs take precedence over the original transcript. Refresh choice labels/lists without resetting edits; clear a selected ID only if it becomes ineligible.
3. Keep raw text in the unsaved screen state only. Do not log it, persist it in an expense, add telemetry, read the clipboard, or forward car lists or expense history to the provider. Do not provide the recognizer with car/category bias lists. Existing user-enabled keyboard input is not a new app speech integration.
4. Use a stable draft UUID as the eventual expense primary key. Keep date and first-save timestamps stable across a retry. Save through an `ExpenseRepository` voice-create operation in a Room transaction: first detect an already committed draft ID, otherwise validate the selected car/category again, enforce the aggregate budget below, and insert once with the exact validated amount.
5. A previously committed draft completes navigation using the stored expense; it does not update it to match later in-memory edits. Serialize/check the ID inside the transaction, not only in the UI. Keep the existing DAO's `ABORT` behavior; do not use `REPLACE` or deduplicate by amount/car/date.
6. Prevent another Save while its write is pending. On recreation, reconcile against the stored draft ID rather than restoring a permanently busy flag. A cancelled transaction must leave no expense. A commit whose success callback was lost must still be recognized on restore/retry.
7. Navigate on success to `CarDetailActivity` for the stored car with a back stack that does not return to a saveable completed form. On failure, retain editable values and show a resource-based error. Cancel/Back never issues an insert or deletes an already committed expense.
8. Preserve database version 3 and all entity/table definitions. Verify persistence with the real repository and in-memory Room test patterns. Do not add a production database setter or unrelated refactor solely to support tests.

### Transactional aggregate budget

- Before a new voice insert, read the selected car's existing INR expense amounts from base rows inside the same Room write transaction. Include every category and date, including deleted categories. Do not use an overflowing SQL `SUM`, floating-point `total()`, a cached UI total, or a nontransactional precheck.
- Convert each `Long` to `BigInteger` before taking its absolute value; this handles `Long.MIN_VALUE`. Add the absolute values and the positive proposed amount with `BigInteger`. Permit insertion only when this budget is at most `Long.MAX_VALUE`. An empty set has budget zero.
- This deliberately conservative absolute-value budget protects all car, category and monthly INR subsets and every summation order, including intermediate sums when older manual/imported values are negative. Negative rows do not create extra headroom. Rows belonging to other cars or currencies do not consume this budget. It does not repair pre-existing unsafe data in those other groups.
- Reject a budget violation without inserting or navigating and retain the editable draft with the product error above. Serialize the budget read and insert, so concurrent voice Saves cannot each spend the same headroom. A retry that finds its draft already committed returns that row before the budget check and does not count it twice.
- Example: with an existing INR 5000 row (500000 paise), a proposed `Long.MAX_VALUE - 500000` paise fits; one paise more does not. Keep existing aggregate queries and unrelated writers unchanged; preventing their independent future overflows is outside this voice-entry change.

### Compatibility and release scope

- Keep minimum API 26 for existing manual entry. Verify the selected voice flow on Android 15/API 35 and Android 16/API 36; below Android 15 it can use the same standard intent when available, but no assistant or provider availability is guaranteed.
- Use compile and target SDK 36 for the implementation. Current Play phone-app submissions require target 36 or higher; this does not require an Android 16 phone or raising `minSdk`. Recheck the submission-time rule before any later publication.
- Retain AGP 8.12.1, Gradle 8.13, Kotlin 1.9.24/KSP 1.9.24-1.0.20, and Room 2.6.1 as the implementation baseline. AppFunctions' compile-37/AGP-9/Room-2.8 migration is no longer needed. Do not import it from the isolated experiment.
- Upgrade the host-test runner from Robolectric 4.12.2 to 4.16.1 for API 35/36 tests; use JDK 21 for API 36 test workers while keeping compilation at JVM 17. Configure test JVM exports only if required by the runner and record the effective dependency/JDK matrix. These are proposed versions, not a passing compatibility claim.
- Include the target-SDK behavior fixes required on the touched screens: system-bar insets, keyboard access to fields/Save, and Back/Cancel under gesture navigation. Correct the known AppCompat menu `showAsAction` lint errors using the `res-auto` namespace; do not suppress lint to pass the build.
- Build a debug test artifact and a release bundle; publication, enrollment, terms acceptance, production signing, and Google Console changes require separate authorization. Updating an existing phone installation requires a compatible signing certificate/version. Never uninstall or clear the user's app data to get a test artifact installed; report a mismatch and arrange a safe test installation through the foreman.

## Decisions and alternatives

| Decision | Choice and trade-off |
| --- | --- |
| Entry workflow | The requester chose an in-app microphone. It works without Android 16 AppFunctions but requires opening Carculator and tapping; it does not fulfill a one-shot command to the system assistant. |
| Recognition API | Use the provider's `RecognizerIntent` activity. Direct `SpeechRecognizer` permits custom inline recording UI but needs app microphone permission and more recording/lifecycle state; it is not required for this workflow. Keyboard dictation alone avoids a launcher but does not provide the requested dedicated microphone action. |
| Parsing | Parse a documented English subset locally, then require correction. Cloud LLM parsing accepts broader wording but adds credentials, data transfer, cost and failure modes; no paid inference was requested. |
| Review UI | Extend the private existing editor for voice-create mode instead of duplicating a save form or exporting it. Unresolved selectors add work but prevent an arbitrary car/category choice. |
| Currency and matching | Retain INR, today, existing records, exact matches, and explicit Save. Do not introduce conversions, fuzzy name guesses, or spoken-date interpretation. |
| Aggregate overflow | Restrict voice Save to a transactional absolute-value budget instead of refactoring every total to arbitrary precision. This can conservatively reject offsetting near-limit values, but it preserves exact existing aggregates and does not expand manual-entry/import behavior. |
| Other assistant routes | Legacy Assistant is not a supported phone fallback. Remote Gemini MCP adds a hosted service and eligibility/handoff uncertainty. Manual Gemini copy/paste adds user steps. The requester selected none of those routes. |
| SDK scope | Include target-36 compliance and its regression checks using the existing AGP 8 toolchain, not the superseded AppFunctions migration. Minimum OS remains 26. |

## Assumptions and boundaries

- **User decisions:** "Add a microphone inside Carculator"; editable prefill with explicit Save; English/INR/today and existing-car/category scope; guided user-run testing on the OnePlus CE3 Lite/Android 15. Carculator is installed and Gemini works by user report, but Gemini is not a prerequisite for this design.
- **Approved design:** Home toolbar entry, provider-owned speech dialog, first-use online-processing explanation, bounded templates/number words, and local deterministic parsing. These specify the chosen workflow; they are not claims of a phone test.
- **Unknown:** The installed recognizer, English model/network availability, current app signing identity/version, and real transcription of Etios. Verify them through guided testing without collecting account credentials or private expense data.
- **Authorization:** The requester's later "approved" authorizes implementation of the checker-reviewed microphone revision `4da09062`. Earlier feasibility approvals do not count as verification of this workflow. Publication, production signing and destructive installation remain unauthorized.

## Out of scope

- Gemini/AppFunctions, legacy App Actions, connected-app registration, remote MCP, in-app cloud AI, and guaranteed hotword/lock-screen/continuous/offline recognition.
- A microphone in every expense field or edit screen, a launcher shortcut, a general-purpose text/share/deep-link gateway, and transcription-based edit/delete/query commands.
- Fuzzy aliases, non-English parsing, non-INR amounts, multiple expenses per sentence, spoken dates/optional expense fields, and automatic car/category creation.
- Schema migrations, destructive upgrade/install workarounds, unrelated manual-entry validation changes, the separate delete-car feature, and unrelated dependency/framework upgrades.
- General aggregate repair or overflow prevention for later manual, CSV-import, or amortization writes. Voice Save must not introduce an aggregate overflow, but it does not change those writers.

## Validation criteria

All checks below are required during implementation, not results of this documentation revision. Report passed, failed, blocked, and not run separately. A synthetic result proves result handling, not real microphone/provider behavior.

| Check | Executable proof |
| --- | --- |
| Parser and resolver | Add `VoiceExpenseParserTest` and `VoiceExpenseDraftTest`. Cover both templates; `5000` and `five thousand` to 500000 paise; supported number structures; exact grouping/precision/overflow boundaries; missing slots; unknown/conflicting currency; malformed/overlong/multi-command text; ambiguous segmentation; normalized car/registration/category matching, duplicates and ineligible records. Run `./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.util.VoiceExpense*Test"`. |
| Capture boundary and lifecycle | Add `MainActivityTest` on APIs 35/36. Assert user-only launch, first-use explanation/Cancel, English recognizer intent, launch exceptions, one pending request, null/blank/malformed/cancelled/overlong results, first-result-only handling, restored pending capture, one private form launch, and no replay/write. Use Robolectric result/Intent facilities, not a new production test seam. |
| Form and persistence | Add `AddExpenseActivityTest` on APIs 35/36 and `VoiceExpenseSaveTest` using real Room operations. Assert no write before Save; visible correct prefill/INR despite a non-INR setting; unresolved/no-record states; edits preserved on list emissions/recreation; exact numeric edits; Cancel/Back; car/category deletion/archival at Save; duplicate taps, failed write, committed-draft retry and lost callback; a new command can save an identical second expense. Include API 26 application/manual-entry smoke coverage. Run `./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.ui.MainActivityTest" --tests "com.kdh.carculator.ui.AddExpenseActivityTest" --tests "com.kdh.carculator.repo.VoiceExpenseSaveTest"` with JDK 21 test workers. |
| Aggregate headroom and destination | Extend real-Room `VoiceExpenseSaveTest` with an existing 500000-paise INR row: reject a proposed `Long.MAX_VALUE - 499999` paise without a new row, then allow `Long.MAX_VALUE - 500000`. After the successful Save, collect real car totals, category totals, monthly totals and per-car/category/all-car cost-per-unit queries without overflow; provide odometer/settings fixtures so cost-per-unit reads produce rows. In `AddExpenseActivityTest`, prove rejection retains edits and successful navigation opens `CarDetailActivity` with its collectors and saved expense. Cover absolute-value accounting for negative rows including `Long.MIN_VALUE`, exclusion of other cars/currencies, two concurrent Saves competing for remaining headroom, and committed-draft retry at the exhausted budget. Use the form/persistence command above; do not substitute pure arithmetic for Room reads. |
| Existing behavior and build | Run the existing unit tests with `./gradlew :app:testDebugUnitTest` once for the SDK/test-runner change, then `./gradlew :app:lintDebug :app:assembleDebug :app:bundleRelease`. Verify unchanged schema/version 3 and inspect merged/release manifests for min 26, target 36, private editor, and no new microphone/network/service/exported boundary. Record effective versions and warning counts. No formatter is configured; do not add one for this work. |
| Rendered app UI | After a successful build, use computer-use video on an accessible Android device/emulator to show the Home action, editable review, correction, cancellation, explicit Save/result, rotation, and manual add/edit under the new target. Check TalkBack labels, 48 dp target, overflow, insets, keyboard, and gesture Back. Label injected-result demonstrations as result handling only. If the surface cannot be reached, state that limitation in the PR and keep the visual check outstanding; no mockup replaces it. |
| Actual speech on the user's phone | Supply guided steps and synthetic Etios/Fuel fixtures. Have the requester record the OnePlus/Android 15 microphone tap, provider prompt, the exact spoken example, resulting INR 5000/Fuel/car review, an edit, Cancel with no new expense, then a new capture and explicit Save with exactly one new expense. Include a word-number attempt, unknown/duplicate car correction, and a recognition cancellation/failure. Record OS/app/provider versions, locale and network condition. Attach the user-provided recording and redacted logs to the PR as owner-run evidence, not as agent computer-use captures. This check remains required even when host tests pass. |
| Installation and later-OS smoke | Before phone installation, establish an owner-approved, data-preserving path with compatible signing/version or a separate safe test device. Verify existing data survives an actual compatible upgrade. Exercise launch, review/Save and manual add/edit on an Android 16 device/emulator as target-36 smoke coverage, plus API 26 manual startup. Do not claim an untested upgrade, recognizer, or OS passed. |

Keep recordings/logs outside the repository and attach proof to the PR. If no Android rendering surface or safe device installation is available, report the concrete blocker and missing criteria before delivery; do not claim the feature verified. The requester has chosen guided real-phone testing, not remote account access, buying/upgrading a phone, or uninstalling an existing app.

## Historical Android 16+ experiment — paused, not current validation

- The requester paused the AppFunctions approach after supplying the Android 15 phone. Its F1–F4 gates are not prerequisites for this in-app design, and their unfinished checks must not be described as passing.
- The [previous committed PRD at `89fe84e`](https://github.com/PaulDaviesC/Carculator/blob/89fe84ec81267a1ad3e0e06ee42728970d5d4d88/docs/prd/assistant-add-expense.md) preserves the full pinned matrix, local compatibility corrections, gate status, and limitations. Independent checker acceptance applied to `60ae14e` only, not this revision.
- On 8 December 2026, an isolated synthetic, disabled `prepareReview(label)` experiment passed 103 unit tests, lint with zero errors/161 warnings, debug/test-APK builds, release-bundle generation and bundle validation after temporary menu corrections. No original app Kotlin source changed. It did not implement expense prefill or exercise physical installation, upgrade, Binder/Gemini handoff, real speech, or publication.
- Evidence: `assistant-feasibility-evidence-menu-compat.zip`, SHA-256 `abc3cca23a9b56f06a222ce9f2defc0525d74266607830e6795ad933c5d1c596`, attached to the [feasibility run](https://platform.warp.dev/tA1X9i7PqCzQWqbQOhLkV8/runs/01a25401-6756-778c-bb04-3abd3cfff36d). Do not count those 103 tests as tests of the new microphone workflow.

## References

- [Android recognition activity and result parameters](https://developer.android.com/reference/android/speech/RecognizerIntent)
- [Activity Result registration, restoration, and testing](https://developer.android.com/training/basics/intents/result)
- [Launching other apps under package visibility](https://developer.android.com/training/package-visibility/use-cases)
- [Direct SpeechRecognizer permission and remote-processing caveats](https://developer.android.com/reference/android/speech/SpeechRecognizer)
- [AGP 8.12 API-36 and Gradle/JDK compatibility](https://developer.android.com/build/releases/agp-8-12-0-release-notes)
- [Robolectric SDK/JDK compatibility](https://robolectric.org/compatibility_table/)
- [SQLite integer sum overflow and input-order behavior](https://www.sqlite.org/lang_aggfunc.html)
- [Play target API requirements, checked 10 December 2026](https://support.google.com/googleplay/android-developer/answer/11926878?hl=en)
- [AppFunctions Android 16+ requirement](https://developer.android.com/ai/appfunctions)
- [Current help: cannot switch back to mobile Assistant](https://support.google.com/gemini/answer/16938321?hl=en)
- [Remote Gemini custom-app eligibility](https://support.google.com/gemini/answer/17209137?co=GENIE.Platform%3DAndroid&hl=en)
