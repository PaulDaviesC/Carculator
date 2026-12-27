# Voice-command quick wins

**Date:** 27 December 2026  
**Implements:** safer spoken amounts, dates, car matching, review UX, negation, and configured currency.  
**Related:** [`voice-commands-v2.md`](voice-commands-v2.md), [`../prd/assistant-add-expense.md`](../prd/assistant-add-expense.md).

This change keeps the interpreter local and deterministic. Nothing is saved until the user taps **Save**. The listening screen still stops only when the user taps **Done**.

## Why

Natural speech was being parsed too greedily. A longer phrase that the grammar did not fully understand was silently reduced to a leftover fragment:

| Spoken | Old prefill | Why it was wrong |
| --- | --- | --- |
| `paid two thousand and fifty rupees for fuel` | ₹50 | `and` after `thousand` broke the phrase; `fifty rupees` won |
| `paid 2 thousand 500 rupees for fuel` | ₹500 | `2 thousand` was ignored; `500` was marked |
| `paid one point five thousand rupees for fuel` | ₹1.50 | `thousand` was left outside the decimal |
| `paid two and a half thousand rupees for fuel` | ₹2 | `and a half thousand` was not a number |
| `paid 5 k for fuel` | ₹5 | spaced `k` was not a scale |
| `paid 1 lac for insurance` | ₹1 | `lac` was not a scale |
| `paid 500 rupees 50 paise for fuel` | ₹500 | paise were dropped |
| `paid 500 plus 200 rupees for fuel` | ₹200 | the first amount was dropped |
| `paid 20 litres of petrol at 100 rupees per litre` | ₹100 | a unit price was treated as the total |
| `odometer four five zero zero zero` | 4 km | only the first digit was read |
| `.5` | 5 | the leading point was stripped as punctuation |

Dates and times were claimed after amounts, so `25 December` and `5 pm` collided with the expense amount. Car matching stayed on the strict v2 marker rule, so ordinary phrases such as `Etios fuel 500` never selected the car. Negation was read only from the first word.

## Number grammar

`NumberGrammar` now accepts:

- `and` after `thousand` / `lakh` / `lac` / `crore` (`two thousand and fifty`)
- mixed digit+word remainders (`2 thousand 500`)
- decimal scales (`one point five thousand`, `1.5 lakh`)
- `a thousand`, `half a lakh`, `two and a half thousand`
- spaced `5 k`
- `lac` / `lacs`
- rupees + paise (`500 rupees 50 paise` → 500.50)
- a leading decimal point (`.5`)
- digit-by-digit odometer readings of three or more single digits (`four five zero zero zero` → 45000)

The typed review field is unchanged: it still accepts digits only, and still rejects `.50` and `5 thousand`.

### No silent partial amounts

If a number phrase starts but cannot be consumed in full, or the sentence contains arithmetic (`plus`, `minus`, …) or a unit-price clause (`100 rupees per litre` next to a volume), the amount stays blank and the review shows:

> The amount could not be read in full, so it was left blank. Enter it yourself.

The interpreter never falls back to the last fragment. Two complete amounts such as `add 5000 and 2000 for fuel` remain a conflict, with each value offered as a chip.

## Dates and times

Dates and times are claimed **before** amounts. Supported forms:

- `today`, `yesterday`, `tomorrow`
- `2 days ago`, `3 weeks ago`
- weekdays, including `last Monday`
- `25 December`, `December 25`, optional four-digit year near the current year
- `25/12/2026`, `25-12-2026`, `2026-12-25` (two-digit years only in these slash/dash forms)
- `5 pm`, `5:30 pm`, `17:30`, and `5.30 pm`. A 24-hour time stays a time even when a later word follows (`at 17:30 for fuel`). An invalid 12-hour time with meridiem (`13:30 pm`) is consumed as an unresolved time, not as money.

A successfully parsed date or time is written onto the expense `occurredAt` or odometer `readingAt` field. Date and time combine even when the date is not today (`yesterday at 5 pm`). Decimal amounts such as `12.50` and `50.00` stay amounts. A following number after a month is a year only when it is a nearby four-digit year and is not immediately followed by a currency marker, so `on 10 May 50` keeps ₹50. The review says the spoken date was applied. If a temporal word is heard but cannot be parsed, the old “date set to now” warning remains. The odometer review shows the applied date and a date picker.

`on 25 December` and `at 5 pm` therefore no longer compete with `500` as amounts.

## Car matching

Precision safeguards stay in place for ordinary English names such as **City**. Distinctive names such as **Etios** resolve in natural positions:

- leading name: `Etios fuel 500`
- after `in` / `on` / `for`: `spent 500 on fuel in Etios`
- followed by a category or amount: `paid 500 for Etios petrol`, `fuel for Etios 500`
- trailing modifiers: `for Etios today`, `for Etios with UPI`

`fuel for Etios 500` now keeps both the car and the amount. A number immediately after a car name is treated as a model suffix only when another amount is already present (`fuel 2000 for XUV 700`).

When exactly one active car exists and the sentence does not try to name a car, that car is selected. A near-miss such as `for Etio` is still a naming attempt, so the sole-car fallback does not fire.

Fuzzy / phonetic near-misses (`Ethios` → `Etios`) become tappable chips. They never auto-select. Names shorter than 5 characters, including `Etio`, stay unmatched. Two cars within one edit produce no suggestion.

Archived cars still suppress suggestions on an exact archived name (`Etios Old`). Their registration last-four digits no longer mark a matching expense amount as “never money”.

## Negation, edit, and query

Edit, delete, query, and negation cues are read anywhere in the sentence, not only at the first word:

- `can you delete the 500 fuel expense`
- `don't add 500 for fuel`
- `I didn't pay 500 for fuel`
- `paid minus 500 rupees for fuel`

These routes stay `Unsupported(EDIT_OR_QUERY)` and never open a positive new-expense draft from Home. `oil change` and `tyre change` remain category / chooser phrases: `change` is ignored when it follows `oil`, `tyre`, or `tire`.

## Currency

Voice drafts use the currency from Settings. The review label, amount chips, saved `currencyCode`, and Save budget all follow that code. Spoken markers for a different currency leave the amount blank. There is still no conversion.

## Review and capture UX

- Conflicting amounts, cars, and categories appear as tappable chips.
- `paid 500 for fuel sorry 600` prefills 600 and offers 500 as a chip. A third amount, as in `paid 500 sorry 600 and 700`, stays a conflict.
- Review screens have an editable transcript, **Re-parse**, and **Speak again**. Re-parse and Speak again reset draft-derived date, truncation, queued odometer, and stale reading state. Copy transcript uses the current transcript. Speak again forwards the capture truncation flag.
- Tapping one conflict chip rebuilds the chip row so sibling choices for that slot disappear.
- Unsupported-command dialogs show what was heard and offer **Try again**.
- The listening screen shows **Getting ready** until `onReadyForSpeech`, then **Listening**, with a short haptic cue.
- Speech near the 1,024-character cap shows a warning. Speech over the cap keeps what fits, warns, and does not silently drop the fact of truncation.

## Trade-offs

| Choice | Trade-off |
| --- | --- |
| Distinctive names resolve without the old closed-set tail | Higher recall for names like Etios. Common-word names still need the marker rule. |
| Sole active car is selected when none is named | Faster for single-car owners. A spoken near-miss still leaves the car empty. |
| Unit-price speech leaves the amount blank | Avoids saving ₹100 when the user meant 20 × 100. The user types the total. |
| Self-correction prefers the later amount | Matches “sorry 600”. The earlier amount stays available as a chip. |
| Fuzzy matches are chips only | `Ethios` is recoverable without guessing. |
| Dates use the device time zone and a fixed “now” in tests | Deterministic tests; the review still lets the user change the date. |

## Tests

- `VoiceQuickWinsTest` covers the failing phrases above, date claiming, car matching, fuzzy chips, archived last-four, self-correction, negation, configured currency, decimal amounts, date+time combinations, year-versus-amount, article-scale remainders, paise conflicts, invalid meridiem times, euro/pound tokens, and `may 500`.
- UI tests cover decimal prefill, re-parse date reset, conflict-chip clearing, the odometer date picker, and truncated-capture restore.
- `VoiceGrammarTest` adds the new spoken amount forms.
- Corpus and UI tests were updated only where they asserted the old broken behaviour (markerless Etios chips, ignored dates, always-INR drafts, silent overlong rejection, listening title before the recognizer is ready).
- The near-miss `Etio`, the overlapping `Fuel for Etios` category, City safeguards, and the two-command case stay rejected.

Run:

```bash
./gradlew testDebugUnitTest assembleDebug
```
