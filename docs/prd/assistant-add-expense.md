# Assistant expense entry

## Summary

Let a user ask a system assistant to prepare one expense for an existing car. Open an editable Carculator form and write the expense only after the user taps **Save**. Evaluate Gemini AppFunctions on Android 16+; do not present discontinued mobile Google Assistant as a supported Android 15 baseline.

Status: feasibility-gated proposal; requester approval of this revision is required. The earlier approval covered the superseded custom-App-Actions design, not this revision. This document authorizes no app implementation, account enrollment, publication, or toolchain change by itself.

## Compatibility and feasibility gates

Facts checked on 8 December 2026:

- Google began removing mobile Assistant access on 3 September 2026. Its current help says users can no longer switch back on phones or tablets. Legacy App Actions documentation does not establish a currently supported Android 15 route.
- AppFunctions is an experimental preview available on Android 16+. Gemini integration requires Connected Apps developer-preview access, a linked Play app, and Google registration/testing/publication.
- The current AppFunctions guide requires compile SDK 37+ and AGP 9.1+. Play phone-app submissions require target API 36+; the extension deadline of 1 November 2026 has passed. The current app compiles and targets API 34.
- Raising `targetSdk` does not raise `minSdk`. Keep manual entry on the existing minimum API 26, including Android 15. Assistant support on Android 15 remains unmet, not silently replaced by manual entry.

The next implementation step, after approval of this revision, is a bounded feasibility spike. Do not build the production expense integration until all gates below have recorded evidence. Use synthetic fixtures, not personal expense data, for the spike.

| Gate | Required evidence and stop condition | Current status |
| --- | --- | --- |
| F1: access and policy | Record the intended phone/OS, Gemini version and locale, Play app/account access, preview admission, account permissions, and terms acceptance. Verify that Google's restrictions on financial details permit this expense-prefill use case. If the policy does not permit its inputs, stop; user approval does not override platform rules. | Unknown; blocked. |
| F2: build compatibility | Produce a tested, pinned SDK/AGP/Gradle/JDK/Kotlin/KSP/Room/test-runner matrix that builds the generated AppFunction while retaining minimum API 26 and a private editor. Confirm generated components do not break Android 15 installation or startup. | Not run; blocked. |
| F3: real Gemini handoff | On the intended Android 16+ phone, demonstrate Gemini discovering a synthetic prepare-only function and opening its explicit immutable `PendingIntent` into a private form with Carculator's process not running and with Carculator backgrounded. Record the applicable sender/creator background-activity-launch opt-ins or documented platform exemption; a foreground-only demonstration does not pass. Do not bypass restrictions by exporting the editor or granting broad background privileges. Record any Gemini handoff confirmation; it does not replace the form's Save. Direct Kotlin, adb and sample-agent calls are not this evidence. | Not run; blocked. |
| F4: deployable single-action scope | Verify that Connected Apps category requirements, at least three capability descriptions, three example prompts, privacy policy, terms and store listing can honestly represent the add-expense-only scope. Obtain the required preview/version approval; do not invent additional actions or claim publication. | Unknown; blocked. |

If a gate fails or its prerequisites are unavailable, report the exact blocker and stop. Do not substitute in-app capture, legacy Assistant, a new backend, or a higher minimum app OS. Attach the feasibility results and exact version matrix to this PRD and obtain approval of the implementation-ready revision before production integration. Release remains blocked until real Gemini acceptance and Google publication also pass.

## Product behavior

1. Subject to the feasibility gates and approval of the changed baseline, support the assistant flow on eligible Android 16+ phones with Gemini connected to Carculator. Keep existing manual entry on API 26+ and verify Android 15 explicitly. Gemini owns microphone capture, recognition, and intent extraction; Carculator does not listen in the background. This is not a promise of universal Gemini/device availability or offline speech processing.
2. Test the spoken request **"Please add rupees 5000 as cost of fuel for Etios"** with Carculator explicitly named or selected in Gemini. Also test `@Carculator` connected-app invocation. Record the actual supported spoken invocation; do not promise that the bare phrase or a retired Assistant query grammar routes to this app.
3. Prefill the matching existing car, Fuel category, amount `5000.00`, INR currency, and the current local date/time. Show the car name and registration, currency, category, amount, date, and **Save** before any write. The user can change the car, amount, category, date, vendor, notes, and optional odometer reading.
4. Support all active categories by their saved English names. Match car names and registrations without case differences and after trimming/collapsing whitespace. Compare registrations with spaces and hyphens removed. Match whole values only; do not use fuzzy matching, substring matching, model guesses, or unconfigured aliases.
5. Auto-select a car only when the union of name and registration matches contains one car. If the car is missing, unknown, or ambiguous, leave the car unselected and explain that the user must choose. Show each choice with its registration to distinguish duplicate names. Do not infer a car from the last screen or from there being only one saved car.
6. If a category is missing, unknown, deleted, or ambiguous after case/whitespace normalization, leave it unselected. Do not default to the first category. If an amount is missing or invalid, leave it blank and show a correction message. Preserve other valid fields so the user can complete the form.
7. Treat supported voice amounts as INR major units. Accept a positive plain decimal string with up to two fractional digits and valid Indian or western comma grouping, such as `5,000` or `1,00,000`. Reject zero, negatives, exponent notation, malformed grouping, currency text in the amount field, fractions of a paise, and values that overflow a signed `Long` after multiplication by 100. Never round, wrap, or trust a model-generated amount without validation. Gemini converts spoken number words into the amount string.
8. Always use INR for this voice flow, even when the display preference differs; display INR prominently and do not change that preference. Accept genuinely omitted currency, `INR`, `rupee` or `rupees` without case differences. A supplied invalid, overlong or unsupported currency clears the amount and requires the user to enter an INR amount; do not normalize it into an omitted currency. Never relabel dollars as rupees or convert currencies. Default the date to now and leave vendor, notes, odometer, and attachment empty; do not extract them from speech.
9. Disable **Save** until an existing car, active category, and valid amount are available. Apply the same amount rules when the user edits this voice draft. If there are no cars or categories, explain what is missing and keep **Save** disabled; do not create records automatically.
10. **Cancel** and Back discard the draft without writing. **Save** inserts one expense and opens that car's expense detail/list view. Disable repeated Save taps while the write is pending. If the write fails, keep the draft and show an error. Recheck the selected car/category before insertion and handle deletion races without a crash.
11. Retain user edits, selected IDs, date, currency, and draft identity through rotation and saved-state restoration. Do not reapply assistant fields when a category/car flow emits or the activity resumes. Retrying the same saved draft must not insert a second expense. A separate function invocation starts a separate unsaved draft; it never silently overwrites an existing draft. No expense is created merely because Gemini calls or retries a function.

## Technical design

### Current app

- `app/src/main/AndroidManifest.xml:11` keeps `AddExpenseActivity` private; only the launcher is exported.
- `app/src/main/java/com/kdh/carculator/ui/AddExpenseActivity.kt:41` requires a car UUID. Its Save handler at line 127 creates an `Expense` through `ExpenseRepository`.
- `app/src/main/java/com/kdh/carculator/data/entity/Car.kt:10` makes registrations unique, but car names are optional and nonunique.
- `app/src/main/java/com/kdh/carculator/data/dao/CarDao.kt:27` can list cars. Categories expose active records through `ExpenseCategoryRepository.observeActive()`.
- `app/src/main/java/com/kdh/carculator/data/KdhDatabase.kt:204` seeds `SYSTEM:FUEL`. Amounts use `Long` minor units; INR 5000 is 500000 paise.
- `app/src/main/java/com/kdh/carculator/util/Formatters.kt:41` rounds and converts without an exact overflow check. Do not use that conversion for unvalidated voice drafts.
- The project uses XML/ViewBinding activities, Room, coroutines, and Robolectric/Truth tests. Follow those patterns; do not add Compose, a DI framework, or an LLM SDK.

### Proposed Gemini contract

- Add one AppFunction named `prepareExpense` under `com.kdh.carculator`. Its purpose is to prepare an editable expense form, not to create a saved expense.
- Accept only four optional nullable strings: `amount`, `category`, `car`, and `currency`. Resolve omitted values as null in the function body; AppFunctions does not apply Kotlin default arguments. Bound amount to 64 characters, category/car to 200 each, and currency to 20. Overlong or invalid fields become unresolved, not crashes.
- Do not accept dates, persistent IDs, save/edit/delete commands, free-form conversation context, or arbitrary Intents. Preserve valid fields when another is unresolved. Do not expose separate list/read/update/delete functions.
- Return a `PendingIntent` for the existing private `AddExpenseActivity`, using a newly constructed explicit Intent and `FLAG_IMMUTABLE | FLAG_ONE_SHOT`. Give every invocation a fresh draft UUID and distinct internal Intent data identity; extras alone do not distinguish PendingIntents. Never reuse a token in a way that overwrites another draft's slots.
- The internal Intent carries only voice-draft mode, the new draft UUID and sanitized strings. Keep the activity non-exported. Do not add an exported voice gateway, public deep-link filter, legacy shortcuts capability, or mutable token.
- The function does not access expense persistence or start the UI directly. Gemini may launch the returned token or ask for handoff confirmation. Report only that an unsaved form is available, not that an expense was added. Return no saved car/category lists, expense history, balances or registration lookup results to Gemini.
- Use factual app metadata and KDoc to describe this prepare-only behavior and INR-only inputs. Describe omitted currency as INR and require the currency argument for explicitly named currency. Metadata is not a security boundary; validate the resulting fields in the app.
- Prove the generated service, permission boundary, serialization of the returned PendingIntent and Gemini handoff in F2/F3. Do not declare a transport working because this design uses API types documented by Google.

### Proposed SDK and release work

- Include the required migration and target-behavior regression checks in the eventual feature scope, rather than leaving an untracked release prerequisite.
- For the current AppFunctions guide, plan compile SDK 37, AGP 9.1.1, Gradle 9.3.1 and JDK 17. Use a compatible Kotlin/KSP setup and verify Room code generation and the Android test runner in F2. Record exact dependency versions there before production work; do not copy the current Kotlin 1.9/KSP 1.9 combination into AGP 9.
- Target API 36 or the higher Play-required level at submission. Keep minimum API 26. Test Android 15 and 16 target-behavior changes, including edge-to-edge insets, keyboard/form usability, Back/Cancel and lifecycle/background behavior.
- API 36 Play compliance alone can use the existing AGP 8.12/Gradle 8.13 toolchain. The larger migration above comes from AppFunctions, not from confusing target SDK with minimum OS.
- Verify release-bundle metadata and Play/Connected Apps approval independently of debug builds. No publication or account/terms acceptance is authorized by this document.

### Boundary, form, and persistence

1. Treat AppFunction input as untrusted prefill data. The generated platform service is the external boundary; the editable form stays private. Require only the platform's documented binding/execution protections, not a caller-provided identity or command flag.
2. Validate the four string parameters before building the immutable token, and validate amount/currency again before Save. An explicit non-INR currency must not become an INR amount. Ignore or reject unsupported fields at the generated schema boundary; no external `expenseId` can select edit mode.
3. Decode only the internal voice-draft fields in `AddExpenseActivity`. Do not forward incoming flags, arbitrary extras or URI grants. Resolve saved cars/categories inside the app only after the user opens the token.
4. Extend the existing add-expense form for voice drafts instead of duplicating its save UI. Add a car selector visible in voice mode, with a genuine unselected state; use name plus registration labels. Give its category selector an unselected state in this mode too. Keep manual create/edit behavior unchanged and do not allow the voice route into edit/delete mode.
5. Add a small `VoiceExpenseDraft`/resolver in `com.kdh.carculator.util` for parameter validation and matching against car/category lists. Keep amount conversion in decimal arithmetic, ending with an exact `Long` conversion. Expose a one-shot car list through `CarRepository` using the existing DAO. Resolve against current records; exclude archived cars from new voice entries.
6. In `AddExpenseActivity`, wait for settings/categories/cars before initial binding, apply assistant prefill once, then treat saved state and user edits as authoritative. Use the function-created draft UUID as the eventual expense primary key; retain it in saved state and reuse it for retries. Keep pending-write and completed state separate from initial prefill.
7. Save through the existing repository/Room path, preserving create timestamps on retries. A retry that finds the same draft UUID already stored completes navigation without another insert. Do not deduplicate separate user commands by amount/car/date; users can incur identical expenses.
8. Keep database version 3 and its schema unchanged. Add no app microphone/network permission, backend, app-owned cloud inference, or secret. Gemini's own processing, connectivity, account access and provider terms are separate prerequisites; do not promise a free or offline assistant service. Add UI strings to resources for unresolved fields and failures.

## Decisions

| Decision | Chosen approach and trade-off |
| --- | --- |
| System assistant versus in-app microphone | System assistant only, per the requester. An in-app microphone is easier to distribute but does not satisfy the requested entry point. |
| Legacy Assistant versus Gemini | Do not rely on discontinued mobile Assistant. Propose a feasibility-first Gemini/AppFunctions route on Android 16+, with preview, policy and SDK costs. This does not meet the earlier Android 15 assistant requirement; requester approval must explicitly accept that change. |
| Preserve Android 15 assistant support versus change the baseline | No supported route has been established for Android 15. Keeping that requirement means pausing this feature, not silently substituting an in-app microphone or manual entry. |
| SDK migration versus blocking dependency | Propose including migration and target-behavior checks in the feature after feasibility. A compliant SDK target is mandatory for Play publication even if a different integration is chosen later. |
| Confirmation | Open an editable form and require Save, exactly as requested. No background write; any Gemini handoff confirmation does not authorize Save. |
| Reuse versus export the form | Keep the form private and return an explicit immutable, single-use PendingIntent. Do not export the existing editor or add a direct external edit/save path. |
| Deterministic matching versus inference | Match saved values, otherwise require a choice. Do not add fuzzy aliases or cloud inference that can pick the wrong car/category or add cost. |
| Currency/date scope | INR and now for voice drafts; manual form fields remain available. Other currencies and spoken dates are deferred. |

## Assumptions and approval boundaries

- **Draft assumption, not user approval:** The instruction to run a maker-checker loop and finalize this PRD permits drafting the recommended Android 16+ Gemini feasibility direction. The requester has not explicitly accepted removal of Android 15 assistant support.
- **Draft assumption, not implementation authorization:** Include the necessary SDK/toolchain migration and target-behavior work in the proposed eventual scope. Approval of the old custom-App-Actions revision does not approve those changes.
- **Unknown, not assumed available:** Intended phone/model, Gemini eligibility, test locale, Play app/account access, preview admission, Google policy suitability and publication approvals. These block feasibility or release as specified above.
- Preserve the agreed English/INR, existing-car/category, editable-form and explicit-Save scope. Start feasibility testing with English and record the actual locale; do not carry custom App Actions' en-US-only or two-text-slot restrictions into AppFunctions.
- Maker-checker acceptance means the document is coherent, not that its assumptions are approved or its gates have passed. Requester approval of this revision must confirm the proposed baseline and migration scope; production work also requires the post-feasibility implementation-ready revision.

## Out of scope

- A legacy Assistant/App Actions fallback, Android 15 assistant-support claims, Gemini Nano, Firebase AI Logic, remote MCP, and app-owned cloud parsing.
- In-app microphone capture, continuous listening, lock-screen bypass, Android Auto, watches, tablets, and smart speakers.
- Expense edit/delete/query commands, car/category creation, speech aliases, other currencies/languages, spoken historical dates, and extraction of optional expense fields.
- Unrelated changes to manual amount rules, schema migrations, unrelated dependency upgrades, broad refactors, or the existing delete-car PRD. Required compatibility migration is proposed in scope, subject to the approval and feasibility gates.

## Validation criteria

Report results separately as passed, failed, blocked or not run. Document review is not runtime proof, and direct invocation is not Gemini speech-routing proof.

1. **Feasibility:** Record F1-F4 evidence, the immutable-token handoff result, the exact tested version matrix and any Google approval limits in this PRD. Obtain requester approval before the spike and approval of the implementation-ready revision before production integration. A missing prerequisite is blocked, not a pass.
2. **Resolver:** Add `VoiceExpenseDraftTest` cases for the example (500000 paise), decimal/grouped amounts, each rejection rule, unsupported currency, unique/duplicate/missing cars, registration normalization, active categories and unresolved parameters. Run `./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.util.VoiceExpenseDraftTest"`.
3. **Function and form:** Add `PrepareExpenseFunctionTest` and `AddExpenseActivityTest` for omitted/overlong inputs; distinct immutable one-shot tokens; private destination and ignored edit/delete IDs; no expense write before Save; unresolved/no-record states; non-INR preferences and unsupported requested currencies; corrections; Cancel; rapid taps; failed/persisted-draft retries; and recreation. Use existing Room/Robolectric patterns and test-side database isolation, not a production test seam. Run `./gradlew :app:testDebugUnitTest --tests "com.kdh.carculator.appfunctions.PrepareExpenseFunctionTest" --tests "com.kdh.carculator.ui.AddExpenseActivityTest"`. Exercise generated parameter dispatch as well as direct Kotlin calls.
4. **Build and compatibility:** After relevant tests, run `./gradlew :app:lintDebug :app:assembleDebug :app:bundleRelease`. Inspect merged manifests and the release bundle for minimum API 26, compliant target SDK, private editor, generated service protections and AppFunctions metadata. Check Room generation and unchanged schema. Run any applicable repository formatter once last; do not add one for this feature.
5. **Manual and draft UI:** Use computer-use video on Android 15 to verify installation/startup, manual add/edit/save, Back/Cancel, insets and keyboard usability without AppFunctions. On Android 16+ also exercise a unique Etios example, duplicate Etios names with different registrations, unresolved amount/category/currency correction, no-record states, Cancel, explicit Save/result and rotation without overwritten edits or duplicate insertion. Include API 26 startup/manual smoke coverage to preserve the existing minimum. Attach media to the PR, not the repository.
6. **Gemini end to end:** On the intended eligible Android 16+ phone with the connected-app preview/version configured, speak the example with Carculator named or selected, once with Carculator's process not running and once with it backgrounded. Capture Gemini's actual transition or handoff confirmation, the populated INR form, and explicit Save/result through computer use. Confirm no expense before Save and one INR 5000 Fuel expense afterward for each invocation. Record phone/OS, Gemini version, locale, invocation, linked Play app, registration/approval state and the valid background-launch privilege chain required by F3. A sample agent, adb launch or fabricated assistant UI cannot replace this evidence.
7. **Release:** Confirm the submission-time target API policy and record Play/Connected Apps approval and publishing evidence before claiming public availability. If device, account, preview, policy or approval evidence is missing, identify it in the PR and foreman handoff; keep the feature/release blocked rather than declaring assistant integration proven.

## References

- [Mobile Assistant discontinuation announcement](https://support.google.com/assistant/thread/457649886/important-update-transitioning-from-google-assistant-to-gemini-on-mobile?hl=en)
- [Current help: cannot switch back to mobile Assistant](https://support.google.com/gemini/answer/16938321?hl=en)
- [AppFunctions preview and Android 16+ runtime support](https://developer.android.com/ai/appfunctions)
- [Current AppFunctions build requirements and generated service](https://developer.android.com/ai/appfunctions/add-appfunctions)
- [AppFunctions PendingIntent guidance and data-sharing restrictions](https://developer.android.com/ai/appfunctions/quality-guidelines)
- [Activity security and PendingIntent background-launch requirements](https://developer.android.com/guide/components/activities/background-starts)
- [Gemini Connected Apps onboarding and listing requirements](https://developer.android.com/ai/appfunctions/create-manage-connected-apps)
- [Play target API requirements](https://support.google.com/googleplay/android-developer/answer/11926878)
- [AGP 8.12 supports API 36](https://developer.android.com/build/releases/agp-8-12-0-release-notes)
- [AGP 9.1 compatibility matrix](https://developer.android.com/build/releases/agp-9-1-0-release-notes)
