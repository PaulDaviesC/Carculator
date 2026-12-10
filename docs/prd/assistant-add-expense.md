# In-app voice expense entry

## Summary and approval status

Add a microphone action inside Carculator. The user opens the app, taps the action, speaks one expense, reviews an editable form, and taps **Save**. Use Android speech recognition for transcription and local deterministic parsing for expense fields. Support the requester's OnePlus CE3 Lite on Android 15 without AppFunctions or a Gemini connection.

**Status: revised proposal; implementation is not approved.** On 10 December 2026, the requester chose **"Add a microphone inside Carculator"** after pausing the Android 16+ approach. This replaces the earlier assistant-originated entry requirement. Keep this document on the existing PR and branch, run the requested independent maker–checker review, and seek approval of the revised document before implementation. Earlier approvals and test results do not approve or verify this design.

## Product behavior

1. Put an **Add expense by voice** microphone action in the Home screen toolbar (`MainActivity`). Keep the existing Add car action and manual expense navigation. Give the microphone an accessible label, a touch target of at least 48 dp, and an overflow entry when toolbar space is insufficient. Do not start listening at app launch or resume.
2. On a tap, launch the installed speech-recognition activity in English (`en-IN`). The microphone button is inside Carculator; the recording prompt belongs to the recognition provider and can appear in a separate activity. Explain before the first launch that the provider may process speech online. Require a **Continue** tap or let the user cancel; remember this explanation locally. This is not Gemini invocation or a promise of offline recognition.
3. Accept the example **"Please add rupees 5000 as cost of fuel for Etios"**. After transcription, open one new, unsaved voice draft. With one matching active Etios and Fuel category, prefill that car, `5000.00`, INR, Fuel, and the current local date/time. Show the recognized text, car name and registration, currency, amount, category, date, and **Save**.
4. Follow the bounded English grammar below, not unrestricted natural-language understanding. Display example wording in the recognition prompt and an explanation when parsing fails. A nonempty but unsupported sentence opens a draft with unresolved fields so the user can complete it manually. Do not fabricate a successful parse or report that an expense was saved.
5. Match saved English car names and category names as whole values, ignoring case and trimming/collapsing whitespace. Also match car registrations after removing spaces and hyphens. Deduplicate name/registration matches by car ID. Select a car only if exactly one nonarchived car matches; otherwise require a choice. Never infer a car from the last screen, a substring, approximate spelling, or there being only one car.
6. Give the voice draft car and category selectors genuine unselected states. Show name plus registration for car choices. Exclude archived cars and deleted categories. Missing, unknown, or duplicate normalized names remain unresolved with a correction message; never select the first list item as a fallback. Preserve independently valid fields.
7. Validate INR amounts without rounding. Accept positive digit amounts with at most two decimal places and valid Indian or western comma grouping, and the defined English number words. Reject zero, negatives, exponent notation, malformed grouping, fractions of a paise, and amounts exceeding signed `Long` minor units. Require correction instead of rounding, overflowing, or taking the first of several amounts.
8. Use INR even if the app's display preference differs, show INR prominently, and do not change that preference. Accept omitted currency or one `INR`, `rupee`, `rupees`, `Rs`, `Rs.`, or `₹` marker next to the amount. An explicit unsupported, conflicting, or unrecognized currency expression leaves the amount blank; do not strip it and relabel the number as INR. No currency conversion.
9. The user can change car, amount, category, date, vendor, notes, and optional odometer. Use the same exact numeric validation for edits to a voice draft; the amount field accepts digits, not spoken-number words or currency markers, and shows a decimal-keyboard hint. Do not extract dates or optional fields from speech; initialize vendor, notes, odometer, and attachment empty. Do not copy the transcript into expense notes.
10. Disable **Save** until an existing nonarchived car, active category, and valid amount are selected and initial loading is complete. Show an actionable empty state when no eligible cars or categories exist. Do not create a car/category automatically. A missing recognizer, permission denial, recognition/network error, cancellation, or empty result creates no draft or expense and leaves manual entry usable.
11. **Cancel**, Back, and leaving an unsaved form through the drawer discard it without writing. **Save** writes one expense, then opens that car's existing detail screen with the saved expense visible in its list. Disable duplicate Save taps while saving; keep the draft and an error on a failed write. Revalidate records at Save so deletion or archival does not produce a crash or a write against a now-ineligible selection.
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
- Convert accepted amounts with `BigDecimal`, multiply by 100, and use an exact `Long` conversion. Maximum is `92233720368547758.07` INR; `.08` at that magnitude overflows. Do not use the existing rounding `Formatters.majorToMinorCurrency()` for voice drafts.

## Technical design

### Current app and change locations

- `app/src/main/java/com/kdh/carculator/ui/MainActivity.kt:26` owns the Home car list. It currently has no voice launcher or options-menu handler; wire the new action, do not assume `menu_main.xml` is already inflated.
- `app/src/main/res/menu/menu_main.xml` and `app/src/main/res/values/strings.xml` are the toolbar/string extension points. Add a microphone vector and resource-based labels, examples, explanations, and errors. Preserve the shared toolbar/drawer in `app/src/main/java/com/kdh/carculator/ui/BaseDrawerActivity.kt`.
- `app/src/main/java/com/kdh/carculator/ui/AddExpenseActivity.kt:41` currently finishes without `carId`; line 127 starts its Save handler. Add an explicit internal voice-create mode that does not require an initially selected car. Do not route this mode through `expenseId`, Update, or Delete.
- `app/src/main/res/layout/activity_add_expense.xml` supplies the existing review/save UI. Add a voice-only transcript/status area and car selector. Add the voice-only unselected category row without changing manual create/edit defaults.
- `app/src/main/java/com/kdh/carculator/repo/Repositories.kt` holds all repositories. Under the same package root, `data/dao/CarDao.kt:27` already lists cars; `ExpenseCategoryDao` exposes active categories and ID lookup. Expose the existing data needed by the voice resolver through these repositories.
- Under `app/src/main/java/com/kdh/carculator/`, `data/entity/Expense.kt` uses a UUID primary key and `Long` minor units. `ExpenseDao.insert()` uses `ABORT`, not replace. `Car.archivedAtEpochMs` and `ExpenseCategory.isDeleted` define voice eligibility.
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
4. Use a stable draft UUID as the eventual expense primary key. Keep date and first-save timestamps stable across a retry. Save through an `ExpenseRepository` voice-create operation in a Room transaction: first detect an already committed draft ID, otherwise validate the selected car/category again and insert once with the exact validated amount.
5. A previously committed draft completes navigation using the stored expense; it does not update it to match later in-memory edits. Serialize/check the ID inside the transaction, not only in the UI. Keep the existing DAO's `ABORT` behavior; do not use `REPLACE` or deduplicate by amount/car/date.
6. Prevent another Save while its write is pending. On recreation, reconcile against the stored draft ID rather than restoring a permanently busy flag. A cancelled transaction must leave no expense. A commit whose success callback was lost must still be recognized on restore/retry.
7. Navigate on success to `CarDetailActivity` for the stored car with a back stack that does not return to a saveable completed form. On failure, retain editable values and show a resource-based error. Cancel/Back never issues an insert or deletes an already committed expense.
8. Preserve database version 3 and all entity/table definitions. Verify persistence with the real repository and in-memory Room test patterns. Do not add a production database setter or unrelated refactor solely to support tests.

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
| Other assistant routes | Legacy Assistant is not a supported phone fallback. Remote Gemini MCP adds a hosted service and eligibility/handoff uncertainty. Manual Gemini copy/paste adds user steps. The requester selected none of those routes. |
| SDK scope | Include target-36 compliance and its regression checks using the existing AGP 8 toolchain, not the superseded AppFunctions migration. Minimum OS remains 26. |

## Assumptions and boundaries

- **User decisions:** "Add a microphone inside Carculator"; editable prefill with explicit Save; English/INR/today and existing-car/category scope; guided user-run testing on the OnePlus CE3 Lite/Android 15. Carculator is installed and Gemini works by user report, but Gemini is not a prerequisite for this design.
- **Proposed details for approval:** Home toolbar entry, provider-owned speech dialog, first-use online-processing explanation, bounded templates/number words, and local deterministic parsing. These specify the chosen workflow; they are not claims of a phone test or separate user instructions.
- **Unknown:** The installed recognizer, English model/network availability, current app signing identity/version, and real transcription of Etios. Verify them through guided testing without collecting account credentials or private expense data.
- **No implementation authorization yet:** The earlier "Approved, please go ahead" approved the Android 16+ synthetic feasibility proposal, not this rewrite. The later assumptions delegation did not authorize an arbitrary workflow change. Obtain approval of the checker-reviewed revision before writing application code.

## Out of scope

- Gemini/AppFunctions, legacy App Actions, connected-app registration, remote MCP, in-app cloud AI, and guaranteed hotword/lock-screen/continuous/offline recognition.
- A microphone in every expense field or edit screen, a launcher shortcut, a general-purpose text/share/deep-link gateway, and transcription-based edit/delete/query commands.
- Fuzzy aliases, non-English parsing, non-INR amounts, multiple expenses per sentence, spoken dates/optional expense fields, and automatic car/category creation.
- Schema migrations, destructive upgrade/install workarounds, unrelated manual-entry validation changes, the separate delete-car feature, and unrelated dependency/framework upgrades.

## Validation criteria

All checks below are required during implementation, not results of this documentation revision. Report passed, failed, blocked, and not run separately. A synthetic result proves result handling, not real microphone/provider behavior.

| Check | Executable proof |
| --- | --- |
| Parser and resolver | Add `VoiceExpenseParserTest` and `VoiceExpenseDraftTest`. Cover both templates; `5000` and `five thousand` to 500000 paise; supported number structures; exact grouping/precision/overflow boundaries; missing slots; unknown/conflicting currency; malformed/overlong/multi-command text; ambiguous segmentation; normalized car/registration/category matching, duplicates and ineligible records. Run `./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.util.VoiceExpense*Test"`. |
| Capture boundary and lifecycle | Add `MainActivityTest` on APIs 35/36. Assert user-only launch, first-use explanation/Cancel, English recognizer intent, launch exceptions, one pending request, null/blank/malformed/cancelled/overlong results, first-result-only handling, restored pending capture, one private form launch, and no replay/write. Use Robolectric result/Intent facilities, not a new production test seam. |
| Form and persistence | Add `AddExpenseActivityTest` on APIs 35/36 and `VoiceExpenseSaveTest` using real Room operations. Assert no write before Save; visible correct prefill/INR despite a non-INR setting; unresolved/no-record states; edits preserved on list emissions/recreation; exact numeric edits; Cancel/Back; car/category deletion/archival at Save; duplicate taps, failed write, committed-draft retry and lost callback; a new command can save an identical second expense. Include API 26 application/manual-entry smoke coverage. Run `./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.ui.MainActivityTest" --tests "com.kdh.carculator.ui.AddExpenseActivityTest" --tests "com.kdh.carculator.repo.VoiceExpenseSaveTest"` with JDK 21 test workers. |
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
- [Play target API requirements, checked 10 December 2026](https://support.google.com/googleplay/android-developer/answer/11926878?hl=en)
- [AppFunctions Android 16+ requirement](https://developer.android.com/ai/appfunctions)
- [Current help: cannot switch back to mobile Assistant](https://support.google.com/gemini/answer/16938321?hl=en)
- [Remote Gemini custom-app eligibility](https://support.google.com/gemini/answer/17209137?co=GENIE.Platform%3DAndroid&hl=en)
