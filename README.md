# Lauscher

Podcast-App als reine Web-App: kein Server, kein Konto, kein Build-Schritt.

- Lokal starten: `python3 -m http.server 8000`, dann http://localhost:8000 öffnen.
- Veröffentlichen: alle Dateien auf einen statischen Webspace mit HTTPS legen, z. B. GitHub Pages.
- Installieren: Seite im Handy öffnen und „Zum Home-Bildschirm“ wählen.

## Android-App mit Android Auto

Der Ordner `android/` enthält eine Android-App mit derselben Oberfläche. Die Wiedergabe übernimmt dort ein Android-Dienst (Media3), den auch Android Auto nutzt.

- Bauen: `cd android && ./gradlew assembleRelease`, Ergebnis in `app/build/outputs/apk/release/`.
- Signatur: `keystore.properties` und `lauscher.jks` gehören in `android/` und nicht ins Repository. Ohne sie wird mit dem Debug-Schlüssel signiert.
- Android Auto: In den Einstellungen von Android Auto zehnmal auf „Version“ tippen, dann im Menü oben rechts unter „Entwicklereinstellungen“ die Option „Unbekannte Quellen“ einschalten.

## Daten

Abos, Hörstand und Warteliste liegen nur im Browser des Geräts (localStorage).
Podcast-Verzeichnis: iTunes Search API von Apple. Audio wird direkt beim jeweiligen Anbieter abgerufen.
