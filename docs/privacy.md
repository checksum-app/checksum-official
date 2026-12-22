# Privacy

Checksum has no server, no accounts, no analytics, no crash reporting and no ads. It never
contacts a server of ours, because there isn't one. This page lists exactly what is kept, where it
goes, and why the app asks for each permission.

## This website

The Checksum website counts page views with Cloudflare Web Analytics. It sets no cookies, keeps
nothing on your device, and Cloudflare says it collects no personal data. The app has no
analytics of any kind.

## What's on your phone

- **Your groups' ledgers**: every expense, payment, note and member of the groups you're in, in
  the app's private storage.
- **Your keys**: one signing key per group, also in private storage.
- **Bill photos** you took or that your group shared with you.
- **Your settings**: your name, appearance, and which plugins are on.

None of it is included in Android's cloud backups or device-to-device transfer. That's
deliberate: a copy of a group key on a second phone could sign a second, conflicting history as
you. A new phone rejoins its groups through the app instead.

## Where it goes

Your data leaves your phone only in the ways you choose, and only to your group:

| How | Who can read it |
|---|---|
| Syncing with a nearby phone (Wi-Fi, hotspot or Bluetooth) | Only phones with the group's invite. Sessions are encrypted end to end. |
| An updates file, code or animated QR you send | Only someone with the group's invite. It's sealed with the group's key. The messenger you send it through sees an unreadable file. |
| A cloud sync file (plugin) | Only the group. The file is sealed with the group's key; your cloud provider can see the file exists, who it's shared with and when it changes, but not what's in it. |
| Bill photos | Your group, along with the expense. Settings, Bill photos turns sharing off. |
| A PDF statement you share | Whoever you share it with. It isn't encrypted. |

**Treat an invite like a key.** An invite holds the group's secret. Anyone who has it can read
the group's updates files and sync with its members, though they can't add anything unless the
creator lets them in. Share invites only with the people you mean to.

**On the local network**, the app broadcasts a small beacon so other phones running Checksum can
find it: a random number that changes every time the app starts, and a port. It doesn't
broadcast your name, your groups or anything about them. The Bluetooth beacon carries the same
random number.

## Plugins

Plugins are off until you turn them on.

- **Receipt scanner**: reads the bill on your phone, offline. Nothing is uploaded or logged. The
  photo is kept with the expense if you save it.
- **UPI payments**: copies a UPI ID and opens your own UPI app, or makes a QR code for it. UPI IDs you enter stay on
  your phone, unless you switch on **Share it with my groups**: then your own ID, and only that, goes
  to everyone in your rupee groups, encrypted like the rest and signed by your phone so nobody can
  swap in another. Switch it off, or remove the plugin, and it's taken off their phones the next
  time they sync (someone may have noted it down by then). Your PIN and bank details are only ever in your UPI app.
- **Cloud file sync**: uses a file in your own cloud storage, through Android's file picker. Checksum
  never signs in to your cloud account.
- **Splitwise import**: reads the spreadsheet you exported, on your phone. It goes nowhere else.

## Permissions

| Permission | Why |
|---|---|
| Camera | Scanning QR codes (invites, member cards, sync codes, animated updates) and photographing bills. |
| Nearby devices (Bluetooth scan, advertise, connect) | Finding and syncing with nearby phones over Bluetooth. On Android 11 and older, Bluetooth discovery needs the location permission instead; the app doesn't use your location. |
| Network access, Wi-Fi state, Wi-Fi multicast | Finding and syncing with phones on the same Wi-Fi or hotspot. |
| Vibrate | Haptic feedback. |

The app asks for the camera and Bluetooth permissions only when you first use something that
needs them.
