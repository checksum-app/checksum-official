# Plugins

Optional features live in plugins, not in the base app. Each plugin is its own Gradle module
under `android/plugins/`, built into the APK, and off until the person turns it on in
Settings, Plugin store. The base app knows nothing about any particular plugin's subject (UPI,
Splitwise, a cloud provider): it only knows the kinds of help a plugin can offer.

| Plugin | Module | Offers |
|---|---|---|
| Receipt scanner | `plugins/receipts` | an expense source: reads a bill into a proposed expense |
| UPI payments | `plugins/upi` | a payment action: UPI IDs and QR codes to pay with in the person's UPI app |
| Cloud file sync | `plugins/cloud` | a sync carrier: keeps a group's updates file in cloud storage |
| Splitwise import | `plugins/splitwise` | a group source: reads Splitwise's export into groups |

## The contract

Plugins depend only on [`plugin-api`](../android/plugin-api/src/main/java/app/dac/plugin/Plugin.kt),
never on the app. A plugin implements `DacPlugin`:

```kotlin
object MyPlugin : DacPlugin {
    override val id = "my-plugin"          // stable: its on/off setting is stored under it
    override val name = "My plugin"
    override val summary = "What it does, and anything that leaves the phone."
    override val version = 1
    override val highlights = listOf("What it does for you, in a few short lines")

    override val expenseSources: List<ExpenseSource> get() = listOf(/* ... */)
}
```

and offers any of four kinds of help:

| Kind | What the app does with it |
|---|---|
| `ExpenseSource` | Shown as an action on the Add expense screen ("Scan receipt"). It reports progress, then hands back an `ExpenseDraft`: a proposed expense in integer minor units. The app fills in its form with it; the person checks it and saves. |
| `PaymentAction` | Draws its own panel on the payment screen, and says whether it can send this payment (`pays`). It can also offer an ID for the person's groups to pay them at (`shared`), which the app passes on for as long as they want it to. When the money has moved, it calls `onPaid` with a note, and the app records the payment. |
| `SyncCarrier` | Keeps and fetches one opaque file per group (already sealed with the group's key). Reading, checking and merging it is the app's job. |
| `GroupSource` | Reads another app's export into plain `GroupDraft`s. The app shows them with their balances and makes the groups, all or nothing. |

## Rules every plugin follows

- **A plugin never writes to the ledger.** It proposes (a draft expense, a paid payment, groups
  to bring over) and the app, with the person's say-so, makes the entries. All the ledger's
  rules still apply.
- **Money is integers.** Drafts carry paise or cents as `Long`, never floating point.
- **No network of our own, no API keys.** Work happens on the phone. A plugin that sends anything
  anywhere says so in its `summary`, and only to somewhere the person chose (their UPI app, their
  own cloud storage).
- **Use the person's colours.** A plugin's screens read `LocalPluginColors` from the app rather
  than hard-coding a theme.
- **Say what it needs.** If it can't run on a phone, `unavailableReason` says why in plain words.
  If it downloads anything when turned on, `download` says how much.

## Adding a plugin

1. Make a module under `android/plugins/<name>/` (copy `plugins/upi/build.gradle.kts` for the
   setup), depending on `:plugin-api` only.
2. Add it to `android/settings.gradle.kts` (`include(":plugins:<name>")`) and to the app's
   dependencies in `android/app/build.gradle.kts`.
3. Add its object to the list in [`Plugins.kt`](../android/app/src/main/java/app/dac/Plugins.kt).
4. Give it unit tests in its own `src/test/`, and add its test task to the Kotlin job in
   [`ci.yml`](../.github/workflows/ci.yml).
5. If it ships third-party code, models or data, add their licences to
   [`THIRD_PARTY_NOTICES.md`](../android/THIRD_PARTY_NOTICES.md) and show them in the plugin's
   own settings.
