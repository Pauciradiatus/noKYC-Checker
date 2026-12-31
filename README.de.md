<img src="docs/icon.svg" width="96" alt="App-Symbol: durchgestrichenes KYC">

# noKYC Checker

[English](README.md) · **Deutsch**

Android-App, die Bitcoin-**Verkaufsangebote gegen Euro** auf fünf P2P-Marktplätzen überwacht und meldet, sobald ein Angebot zu deinem Filter passt. Tor und Nostr sind eingebaut, ein eigener Server ist nicht nötig.

Die App handelt nicht. Sie liest nur öffentliche Angebote; gekauft wird auf dem jeweiligen Marktplatz.

## Funktionen

- **Filter:** Betrag in Euro (min./max.), Premium in Prozent (min./max.), Zahlungsmethoden
- **Meldungen:** Pop-up mit Ton, E-Mail (SMTP), Telegram-DM (eigener Bot), Nostr-DM (NIP-17, wahlweise zusätzlich NIP-04)
- **Statistik:** Verlauf des Premiums je Marktplatz (Median) für Woche, Monat, Jahr oder einen eigenen Zeitraum; aufgezeichnet wird nur auf dem Gerät
- **Hintergrundprüfung** im einstellbaren Takt, auch nach einem Neustart des Geräts
- Jedes Angebot wird nur einmal gemeldet; nicht zustellbare Meldungen werden bis zu 24 Stunden lang erneut versucht

## Marktplätze

| Marktplatz | Abfrage |
| --- | --- |
| Bisq 1 | Direkt im Bisq-P2P-Netz: Anfrage an einen Seed-Node über Tor. Die öffentliche Markt-Schnittstelle lieferte im Dezember 2026 nur leere Listen. |
| Bisq Easy | Direkt im Bisq-2-P2P-Netz über Tor (Anmeldung, Arbeitsnachweis, Bestandsabgleich). Der erste Abgleich lädt viele Daten. |
| RoboSats | Orderbücher der Koordinatoren über deren Onion-Adressen |
| Hodl Hodl | Öffentliche REST-Schnittstelle, über Tor oder wahlweise direkt |
| Mostro | Signierte Angebote auf Nostr-Relays (NIP-69) |

Ein Betrag passt, sobald sich die Spanne des Angebots mit der gesuchten Spanne überschneidet. Das Premium stammt vom Angebot selbst oder wird bei Festpreisen aus dem Marktkurs berechnet (mempool.space, ersatzweise Kraken, Coinbase oder RoboSats).

## Datenschutz

- Alle Verbindungen laufen über den eingebauten Tor-Client, getrennt nach Dienst. Ausnahmen: E-Mail wird standardmäßig direkt versendet, und Hodl Hodl lässt sich ohne Tor abfragen. Beides ist in der App einstellbar.
- Passwort, Bot-Token und Nostr-Schlüssel liegen verschlüsselt auf dem Gerät (Android Keystore). Es gibt keine Backups in die Cloud, keine Auswertung deiner Nutzung und keine Werbung.
- Telegram-Nachrichten sind nicht Ende-zu-Ende-verschlüsselt, und Telegram kennt den Empfänger. Wer das vermeiden will, nutzt Nostr.

## Bauen

Mit Android Studio oder Gradle (JDK 17, Gradle 8.9 oder neuer):

```
gradle :app:testDebugUnitTest :app:assembleRelease
```

Ohne die Umgebungsvariablen `KEYSTORE` und `KEY_PASS` wird mit dem Debug-Schlüssel signiert. `scripts/build-offline.sh` baut die APK ohne Google- und Maven-Server.

## Stand der Prüfung

Bisq 1 und Bisq Easy wurden gegen den Programmcode der Originalversionen (1.10.13 und 2.1.16) getestet, die übrigen Schnittstellen gegen nachgestellte Server. Systematische Tests auf echten Geräten und gegen die echten Netze stehen noch aus.

## Fremde Bestandteile

`libtor.so` 0.4.9.9.1 aus [tor-android](https://github.com/guardianproject/tor-android) des Guardian Project (Lizenzen siehe dort). SHA-256:

```
8b10fb4e32448dfe253663327aa8919699c6bca98977734af5ba7dd016cedf14  arm64-v8a
dfc270a2b1e778a676cd53c78f5b550468a9a13904734241cd14186acf6dd8b8  armeabi-v7a
3eafef07fad71594246e64dc97a412af5d7815025fde1f8dba4a3e9a180c3c58  x86_64
```

## Spenden

Bitcoin (Lightning, BIP-353): `₿fringesight85@phoenixwallet.me`

## Lizenz

MIT, siehe [LICENSE](LICENSE). Das Projekt steht in keiner Verbindung zu den genannten Marktplätzen.
