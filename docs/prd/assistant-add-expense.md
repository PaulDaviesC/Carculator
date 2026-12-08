# Assistant expense entry

## Summary

Let a user ask an Android assistant to prepare one expense for an existing car. Open an editable Carculator form and write the expense only after the user taps **Save**. Use Google Assistant custom App Actions for the Android 15 baseline. This specification does not promise that legacy App Actions work in Gemini.

Status: proposed; implementation requires approval of this revision.

## Product behavior

1. Support the flow on Android 15 (API 35) and later phones where Google Assistant and App Actions are available. Keep the app's existing minimum Android version and manual entry paths. The assistant owns microphone capture, speech recognition, and intent extraction; Carculator does not listen in the background.
2. Support an explicit invocation such as: **"Hey Google, open Carculator and please add rupees 5000 as cost of fuel for Etios."** Register the action phrase after the app invocation. The bare sentence without an app name is not a routing guarantee.
3. Prefill the matching existing car, Fuel category, amount `5000.00`, INR currency, and the current local date/time. Show the car name and registration, currency, category, amount, date, and **Save** before any write. The user can change the car, amount, category, date, vendor, notes, and optional odometer reading.
4. Support all active categories by their saved English names. Match car names and registrations without case differences and after trimming/collapsing whitespace. Compare registrations with spaces and hyphens removed. Match whole values only; do not use fuzzy matching, substring matching, model guesses, or unconfigured aliases.
5. Auto-select a car only when the union of name and registration matches contains one car. If the car is missing, unknown, or ambiguous, leave the car unselected and explain that the user must choose. Show each choice with its registration to distinguish duplicate names. Do not infer a car from the last screen or from there being only one saved car.
6. If a category is missing, unknown, deleted, or ambiguous after case/whitespace normalization, leave it unselected. Do not default to the first category. If an amount is missing or invalid, leave it blank and show a correction message. Preserve other valid fields so the user can complete the form.
7. Treat voice amounts as INR major units. Accept a positive plain decimal with up to two fractional digits and valid Indian or western comma grouping, such as `5,000` or `1,00,000`. Reject zero, negatives, exponent notation, malformed grouping, currency text in the numeric slot, fractions of a paise, and values that overflow a signed `Long` after multiplication by 100. Never round or wrap a voice amount. Assistant, not Carculator, converts spoken number words to a numeric slot.
8. Always use INR for this voice flow, even when the app's display preference is another currency; display INR prominently and do not change that preference. Limit voice query patterns to rupees/INR or omitted currency. Default the date to now and leave vendor, notes, odometer, and attachment empty; do not extract them from speech.
9. Disable **Save** until an existing car, active category, and valid amount are available. Apply the same amount rules when the user edits this voice draft. If there are no cars or categories, explain what is missing and keep **Save** disabled; do not create records automatically.
10. **Cancel** and Back discard the draft without writing. **Save** inserts one expense and opens that car's expense detail/list view. Disable repeated Save taps while the write is pending. If the write fails, keep the draft and show an error. Recheck the selected car/category before insertion and handle deletion races without a crash.
11. Retain user edits, selected IDs, date, currency, and draft identity through rotation and saved-state restoration. Do not reapply assistant fields when a category/car flow emits or the activity resumes. Retrying the same saved draft must not insert a second expense. A separate assistant invocation starts a separate unsaved draft; it never silently overwrites an existing draft.

## Technical design

### Current app

- `app/src/main/AndroidManifest.xml:11` keeps `AddExpenseActivity` private; only the launcher is exported.
- `app/src/main/java/com/kdh/carculator/ui/AddExpenseActivity.kt:41` requires a car UUID. Its Save handler at line 127 creates an `Expense` through `ExpenseRepository`.
- `app/src/main/java/com/kdh/carculator/data/entity/Car.kt:10` makes registrations unique, but car names are optional and nonunique.
- `app/src/main/java/com/kdh/carculator/data/dao/CarDao.kt:27` can list cars. Categories expose active records through `ExpenseCategoryRepository.observeActive()`.
- `app/src/main/java/com/kdh/carculator/data/KdhDatabase.kt:204` seeds `SYSTEM:FUEL`. Amounts use `Long` minor units; INR 5000 is 500000 paise.
- `app/src/main/java/com/kdh/carculator/util/Formatters.kt:41` rounds and converts without an exact overflow check. Do not use that conversion for unvalidated voice drafts.
- The project uses XML/ViewBinding activities, Room, coroutines, and Robolectric/Truth tests. Follow those patterns; do not add Compose, a DI framework, or an LLM SDK.

### App Actions contract

Add `app/src/main/res/xml/shortcuts.xml` and reference it with `android.app.shortcuts` metadata on the launcher activity.

- Capability: `custom.actions.intent.ADD_CAR_EXPENSE`.
- Fulfillment: explicit `android.intent.action.VIEW` to `com.kdh.carculator.ui.VoiceExpenseActivity` in `com.kdh.carculator`.
- Parameters: `amount` (`https://schema.org/Number`), `category` (`https://schema.org/Text`), and `car` (`https://schema.org/Text`).
- Map them to extras `voiceAmount`, `voiceCategory`, and `voiceCar`. Do not accept currency, date, car UUID, category UUID, expense UUID, or save/edit/delete commands from an external caller.
- Make all three parameters optional in the fulfillment so it also serves as the required no-required-parameter fallback. Preserve any supplied slots when opening an incomplete draft.
- Use exactly two text slots, within Google's custom-intent limit. Store English query patterns in `app/src/main/res/values/strings.xml` with literal `$` placeholders.

Register these bounded phrase shapes, with and without the leading `please`:

- `add rupees $amount as cost of $category for $car`
- `add INR $amount as cost of $category for $car`
- `add $amount as cost of $category for $car`
- `add rupees $amount for $category for $car`

The assistant chooses whether to invoke the action. An unsupported phrase, locale, assistant, or missing Google registration can prevent any intent from reaching the app.

### Boundary, form, and persistence

1. Add an exported `VoiceExpenseActivity` as a small create-only gateway. Accept only `ACTION_VIEW` and the three documented slots; reject other actions. Check extra types and input bounds (amount: 64 characters; car/category: 200 each); invalid slots become unresolved fields, not crashes. Do not copy the incoming Intent, flags, arbitrary extras, or URI grants into the private form.
2. Read text slots as strings. Accept a numeric slot encoded as a string or finite primitive number, convert it to a decimal string, and run the same exact amount validation. Ignore unsupported extra types. This is prefill data, not proof of the caller's identity.
3. Construct a new explicit internal Intent to the non-exported `AddExpenseActivity`, carrying only the voice-draft mode and sanitized slots. Finish the gateway. It must not access persistence or honor an external `expenseId`, even if one is supplied.
4. Extend the existing add-expense form for voice drafts instead of duplicating its save UI. Add a car selector visible in voice mode, with a genuine unselected state; use name plus registration labels. Give its category selector an unselected state in this mode too. Keep manual create/edit behavior unchanged and do not allow the voice route into edit/delete mode.
5. Add a small `VoiceExpenseDraft`/resolver in `com.kdh.carculator.util` for slot validation and matching against car/category lists. Keep amount conversion in decimal arithmetic, ending with an exact `Long` conversion. Expose a one-shot car list through `CarRepository` using the existing DAO. Resolve against current records; exclude archived cars from new voice entries.
6. In `AddExpenseActivity`, wait for settings/categories/cars before initial binding, apply assistant prefill once, then treat saved state and user edits as authoritative. Use a new draft UUID as the eventual expense primary key; retain it in saved state and reuse it for retries. Keep pending-write and completed state separate from initial prefill.
7. Save through the existing repository/Room path, preserving create timestamps on retries. A retry that finds the same draft UUID already stored completes navigation without another insert. Do not deduplicate separate user commands by amount/car/date; users can incur identical expenses.
8. Keep database version 3 and its schema unchanged. No new microphone/network permissions, backend, secret, or billable service is required. Add UI strings to resources, including actionable unresolved-field and save-failure messages.

## Decisions

| Decision | Chosen approach and trade-off |
| --- | --- |
| System assistant versus in-app microphone | System assistant only, per the requester. An in-app microphone is easier to distribute but does not satisfy the requested entry point. |
| Assistant versus Gemini AppFunctions | Custom App Actions supports the Android 15 baseline. AppFunctions requires Android 16+ at runtime and the current guide requires compile SDK 37+/AGP 9.1+ plus Connected Apps onboarding. Do not add that upgrade or claim Gemini support in this change. |
| Built-in versus custom intent | Use a custom intent because the current built-in index has no car-expense-logging action. The cost is en-US-only custom-intent support and a bounded phrase grammar. |
| Confirmation | Open an editable form and require Save, exactly as requested. No background write or spoken-confirmation system. |
| Reuse versus export the form | Keep the existing form private and add a sanitized create-only gateway. Exporting the existing editor could expose edit/delete behavior to other apps. |
| Deterministic matching versus inference | Match saved values, otherwise require a choice. Do not add fuzzy aliases or cloud inference that can pick the wrong car/category or add cost. |
| Currency/date scope | INR and now for voice drafts; manual form fields remain available. Other currencies and spoken dates are deferred. |

## Assumptions and deployment prerequisites

- **Assumption:** "Either Gemini or Google assistant" permits Google Assistant alone for the first release. This is not universal support for every Android 15+ phone or Gemini-only configuration.
- **Assumption:** Acceptance of the proposed English/INR scope includes Google's required `en-US` device and Assistant locale. An en-IN-only or Hindi assistant configuration is not supported by custom intents.
- **Assumption:** The requester can provide a compatible Assistant test device/account and complete Play registration/review. Publication status, device model, and Play Console access have not been verified.
- App Actions needs Google Play publication for user deployment; a sideloaded APK and a launcher shortcut alone do not establish voice invocation. Follow Google's current test-release and App Actions review procedure with the correct Play/Google/Android Studio account.
- Public deployment and Google approval are external release steps, not effects of merging the code. If the legacy Assistant path is unavailable on the intended device, report the blocker; do not replace it with in-app capture or describe Gemini support without a separate approved integration.

## Out of scope

- Gemini AppFunctions, Connected Apps onboarding, Gemini Nano, Firebase AI Logic, remote MCP, and paid cloud parsing.
- In-app microphone capture, continuous listening, lock-screen bypass, Android Auto, watches, tablets, and smart speakers.
- Expense edit/delete/query commands, car/category creation, speech aliases, other currencies/languages, spoken historical dates, and extraction of optional expense fields.
- Unrelated changes to manual amount rules, schema migrations, toolchain upgrades, broad refactors, or the existing delete-car PRD.

## Validation criteria

The implementation PR must report each result separately. A direct Android intent proves fulfillment, not Assistant speech routing.

1. Add resolver tests under `app/src/test/java/com/kdh/carculator/util/VoiceExpenseDraftTest.kt` for the example (500000 paise), decimal/grouped amounts, each distinct rejection rule, unique/duplicate/missing car matches, registration normalization, active category matching, and unresolved slots. Run `./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.util.VoiceExpenseDraftTest"`.
2. Add Robolectric activity tests for the gateway/form boundary, including injected edit/delete extras; valid prefill without writes; unresolved/no-record states; non-INR preferences; user corrections; Cancel; one Save/rapid taps; failed-save retry; persisted-draft retry; and recreation without overwritten edits or duplicate insertion. Use an isolated Robolectric application database and the repository's existing Room test setup; reset cached database instances from test code, without adding a test-only production seam. Run `./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.ui.VoiceExpenseActivityTest" --tests "com.kdh.carculator.ui.AddExpenseActivityTest"`.
3. After relevant tests pass, run `./gradlew :app:lintDebug :app:assembleDebug`. Verify the merged manifest keeps the editor private and the packaged shortcuts declare the three slots, correct gateway, and fallback. Run any applicable repository formatter once at the end; do not add a formatter for this feature.
4. On Android 15 and a later available Android version, use computer-use verification to exercise the running app with two cars named Etios but different registrations. Capture video of valid prefill through explicit Save and the resulting expense, duplicate-name selection, and Cancel without a write. Include a unique-car fixture for the original example, amount/category correction, and rotation/state retention. Attach the media to the implementation PR, not the repository.
5. On an eligible Android 15+ phone with the App Actions test release/preview configured and device/Assistant locale `en-US`, invoke the exact example through Google Assistant. Capture the assistant-originated transition, populated INR form, and Save/result with computer use. Confirm the example writes nothing before Save and one INR 5000 Fuel expense afterward. Record device/OS, locale, test-release/registration state, and the assistant used; do not infer Gemini compatibility.
6. If the account, device, or Google registration is unavailable, identify that exact verification blocker in the PR and foreman handoff. Mark Assistant end-to-end acceptance as pending, not passed; do not substitute an adb launch, fabricated assistant UI, or in-app transcript for that evidence. Do not declare the assistant integration proven until criterion 5 passes.

## References

- [Custom intents: en-US, two-text-slot limit, query patterns](https://developer.android.com/develop/devices/assistant/custom-intents)
- [Build App Actions: prerequisites, testing, publication](https://developer.android.com/develop/devices/assistant/get-started)
- [Shortcuts capability schema and fallback fulfillment](https://developer.android.com/develop/devices/assistant/action-schema)
- [Current built-in intent index](https://developer.android.com/reference/app-actions/built-in-intents/bii-index)
- [AppFunctions runtime support](https://developer.android.com/ai/appfunctions)
- [Current AppFunctions build requirements](https://developer.android.com/ai/appfunctions/add-appfunctions)
- [Gemini Connected Apps onboarding](https://developer.android.com/ai/appfunctions/create-manage-connected-apps)
