<img src="docs/icon.svg" width="96" alt="App icon: KYC crossed out like a prohibition sign">

# noKYC Checker

**English** · [Deutsch](README.de.md)

Android app that watches **offers to sell Bitcoin for euros** on five P2P marketplaces and alerts you as soon as one matches your filter. Tor and Nostr are built in, and you don't need a server of your own.

The app does not trade. It only reads public offers; you buy on the marketplace itself.

> The app's interface is currently in German only, and it only covers offers priced in euros (EUR).

## Features

- **Filter:** amount in euros (min/max), premium in percent (min/max), payment methods
- **Alerts:** pop-up with sound, email (SMTP), Telegram DM (through your own bot), Nostr DM (NIP-17, optionally NIP-04 as well)
- **Statistics:** premium history per marketplace (median) for a week, a month, a year or a custom period, recorded only on your device
- **Background checks** at an interval you choose, resumed after the device restarts
- Each offer is reported only once; alerts that can't be delivered are retried for up to 24 hours

## Marketplaces

| Marketplace | How offers are fetched |
| --- | --- |
| Bisq 1 | Directly from the Bisq P2P network, by asking a seed node over Tor. In December 2026 the public market API returned only empty lists. |
| Bisq Easy | Directly from the Bisq 2 P2P network over Tor (handshake, proof of work, inventory sync). The first sync downloads a lot of data. |
| RoboSats | Order books of the coordinators through their onion addresses |
| Hodl Hodl | Public REST API, over Tor or optionally without it |
| Mostro | Signed offers on Nostr relays (NIP-69) |

An amount matches when the offer's range overlaps the range you are looking for. The premium comes from the offer itself or, for fixed-price offers, is calculated from the market price (mempool.space, with Kraken, Coinbase and RoboSats as fallbacks).

## Privacy

- All connections go through the built-in Tor client, isolated per service. There are two exceptions: email is sent directly by default, and Hodl Hodl can be queried without Tor. You can change both in the app.
- Your email password, bot token and Nostr key are stored encrypted on the device (Android Keystore). There are no cloud backups, no analytics and no ads.
- Telegram messages are not end-to-end encrypted, and Telegram knows who receives them. Use Nostr if you want to avoid that.

## Building

With Android Studio or Gradle (JDK 17, Gradle 8.9 or later):

```
gradle :app:testDebugUnitTest :app:assembleRelease
```

Without the environment variables `KEYSTORE` and `KEY_PASS`, the APK is signed with the debug key. `scripts/build-offline.sh` builds the APK without Google or Maven servers.

## Testing status

Bisq 1 and Bisq Easy were tested against the code of the original releases (1.10.13 and 2.1.16), the other interfaces against simulated servers. Systematic testing on real devices and against the live networks is still to be done.

## Third-party components

`libtor.so` 0.4.9.9.1 from the Guardian Project's [tor-android](https://github.com/guardianproject/tor-android) (see there for licenses). SHA-256:

```
8b10fb4e32448dfe253663327aa8919699c6bca98977734af5ba7dd016cedf14  arm64-v8a
dfc270a2b1e778a676cd53c78f5b550468a9a13904734241cd14186acf6dd8b8  armeabi-v7a
3eafef07fad71594246e64dc97a412af5d7815025fde1f8dba4a3e9a180c3c58  x86_64
```

## Donations

Bitcoin (Lightning, BIP-353): `₿fringesight85@phoenixwallet.me`

## License

MIT, see [LICENSE](LICENSE). This project is not affiliated with any of the marketplaces listed above.
