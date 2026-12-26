# FamilySupport

Fernwartung von Android zu Android: Bildschirm übertragen und Gerät bedienen, direkt zwischen zwei Handys.
Eine App für beide Seiten (Android 8 oder neuer), geschrieben in Kotlin mit WebRTC.

## Benutzung

**Hilfe bekommen**

1. App öffnen und *Link senden* antippen oder den QR-Code scannen lassen.
2. Meldet sich jemand, am Telefon den angezeigten Code vergleichen und annehmen. Beide Geräte zeigen denselben.
   **Ohne selbst um Hilfe gebeten zu haben, immer ablehnen**; der Link wird dann ungültig.
3. Bildschirmfreigabe bestätigen (bei *Link senden* schon vorher).
4. Einmalig: *Fernsteuerung einrichten*. Android verlangt, dass man diese Bedienungshilfe selbst einschaltet.
   Bei einer APK außerhalb des Play Stores ist der Schalter ab Android 13 zunächst gesperrt:
   *App-Info → ⋮ → Eingeschränkte Einstellungen zulassen*.

**Helfen**

Den zugeschickten Link antippen. Oder in der App unten *Ich möchte jemandem helfen* wählen und dort *QR-Code scannen* oder
*Link einfügen*.

| Geste | Wirkung |
|---|---|
| Tippen, Wischen, langes Drücken, Zoomen | wird sofort auf dem anderen Gerät ausgeführt |
| Vom Seitenrand wischen, Zurück-Taste | Zurück auf dem anderen Gerät |
| Von unten wischen / dabei halten | Startbildschirm / Letzte Apps auf dem anderen Gerät (bei Gestensteuerung) |
| Von oben wischen | Benachrichtigungen auf dem anderen Gerät |
| Blase antippen | App minimieren, die Sitzung läuft weiter; erneut antippen holt sie zurück |
| Blase gedrückt halten | Menü: Systemtasten, Texteingabe, Verbindung beenden |

**Helfen im Browser**

Der Link öffnet eine Seite, auf der man auch ohne App helfen kann, zum Beispiel am PC. Sie bedient sich wie die App; zusätzlich gilt:

| Eingabe | Wirkung |
|---|---|
| Tastatur, Einfügen mit Strg+V | Text im ausgewählten Feld des anderen Geräts |
| Mausrad | Scrollen |
| Rechte Maustaste, Esc | Zurück |
| Blase | Menü: Systemtasten, Texteingabe, Vollbild, kleines Fenster, Verbindung beenden |

Hilfe *bekommen* geht nur mit der App, denn Browser dürfen das Handy nicht bedienen.

## Gültigkeit der Links

Ein Link gilt während der Sitzung und 30 Minuten darüber hinaus; unbenutzt ebenfalls 30 Minuten.
In dieser Zeit kann sich die helfende Person erneut verbinden, solange die Freigabe läuft.
*Freigabe beenden* trennt sofort, *Neuer Link* macht den alten sofort ungültig.

## Funktionsweise und Sicherheit

- Bild und Steuerung laufen verschlüsselt und direkt zwischen den Geräten (WebRTC, ohne Relay).
- Nur zum Kennenlernen dient der öffentliche PeerJS-Server. Die Nachrichten darüber sind mit einem Schlüssel aus dem
  Link verschlüsselt (AES-GCM), der Server kann also weder mitlesen noch sich dazwischenschalten.
- STUN-Server von Google und Cloudflare teilen den Geräten ihre öffentliche Adresse mit.
- **Der Link allein genügt nicht:** Jede neue Verbindung muss nach Vergleich des Codes angenommen werden. Danach darf sich
  dasselbe Gerät bis zum Ende der Freigabe ohne Rückfrage neu verbinden.
- **Der Code entlarvt auch einen Zwischenmann:** Beide Geräte berechnen ihn aus frisch erzeugten Schlüsseln (ECDH), auf die sie
  sich vorher festlegen. Säße jemand mit dem Link dazwischen, sähen beide verschiedene Codes (Zufallstreffer 1 : 10 000 je
  Versuch, nach zehn Anfragen gilt der Link nicht mehr). Verbindungsdaten ohne passende Signatur werden verworfen.
- **Der Code sagt nicht, wer am Telefon ist.** Wer sich am Telefon als jemand anderes ausgibt, kann den richtigen Code nennen.

## Geringe Verzögerung

- Berührungen werden live übertragen, auf dem anderen Gerät folgt der Bildschirm dem Finger. Nur Wischgesten vom Rand
  werden am Stück geschickt, weil erst ihr Ende zeigt, welche Systemgeste gemeint ist.
- Der Empfänger zeigt jedes Bild sofort an, statt zu puffern; der Sender verteilt große Bilder nicht über längere Zeit.
- Hardware-H.264 falls vorhanden, bis zu 60 Bilder/s, hohe Startqualität und WLAN ohne Stromsparpausen.

## Grenzen

Ohne Relay kommt in manchen Mobilfunk- oder Firmennetzen keine Verbindung zustande; dann hilft WLAN.
Geschützte Inhalte, etwa in vielen Banking-Apps, zeigt Android in der Übertragung schwarz an.
Ab Android 15 beendet das Sperren des Bildschirms die Freigabe.

## Web-Version und Link-Seite

Messenger machen nur `https`-Links antippbar. Der Link führt deshalb auf die statische Seite in `docs/`. Sie öffnet die App oder verbindet direkt im Browser;
der Schlüssel im Link wird dabei nicht an GitHub übertragen.
Dafür einmalig GitHub Pages einschalten: *Settings → Pages → Branch `main`, Ordner `/docs`*
(bei privaten Repositories nur mit bezahltem GitHub-Plan). Für eine andere Adresse `joinHost` und `joinPath` in `app/build.gradle.kts` anpassen.

## Release

*Actions → Release → Run workflow*, Version eingeben. Pushes und Pull Requests werden nur gebaut und getestet.

Damit sich neue Versionen über alte installieren lassen, einmalig einen festen Signaturschlüssel hinterlegen und gut sichern:

```sh
keytool -genkeypair -keystore release.keystore -storetype PKCS12 -alias familysupport -keyalg RSA -keysize 3072 -validity 10000
base64 -w0 release.keystore | gh secret set ANDROID_KEYSTORE_BASE64
gh secret set ANDROID_KEYSTORE_PASSWORD
```

## Entwicklung

Voraussetzungen: JDK 21 und Android SDK (am einfachsten über Android Studio).

```sh
./gradlew testDebugUnitTest lintDebug
node --test web-test/*.mjs               # Web-Version
./gradlew installDebug                   # angeschlossenes Gerät
./gradlew installDebug -Pabis=x86_64     # Emulator
```

Eigener Vermittlungsserver ([PeerServer](https://github.com/peers/peerjs-server)): `-PsignalingUrl=https://example.com/`.

| Paket | Inhalt |
|---|---|
| `core` | Ticket, Verschlüsselung, Signalisierung, Gesten; ohne Android-Abhängigkeit, mit Tests |
| `rtc` | WebRTC-Verbindung und Bildschirmaufnahme |
| `host` | Gerät, das Hilfe bekommt: Freigabe und Fernsteuerung |
| `supporter` | Gerät, das hilft: Anzeige, Touch-Weitergabe, Blase |
| `docs/` | Web-Version der helfenden Seite: `core.js` Protokoll, `app.js` Oberfläche |
