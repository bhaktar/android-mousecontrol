# WLAN Touchpad

Das Android-Handy wird über das WLAN zum Touchpad für einen Windows-PC.

| Geste | Wirkung |
|---|---|
| 1 Finger wischen | Mauszeiger bewegen |
| Tippen / Tippen mit 2 Fingern | Linksklick / Rechtsklick |
| 2 Finger wischen | Scrollen |
| Tippen, sofort wieder berühren und halten | Ziehen |
| „Links“ halten und auf der Fläche wischen | Ziehen |
| ⋮ oben rechts | Lautstärke, Zeigergeschwindigkeit, Verbinden/Trennen |

## Einrichten
Download: [neuestes Release](https://github.com/bhaktar/android-mousecontrol/releases/latest)

1. `WlanTouchpad.exe` starten (benötigt die .NET 9 Desktop Runtime oder neuer). Die Windows-Firewall-Abfrage
   für **private Netzwerke** zulassen.
2. APK auf dem Handy installieren (Android 8 oder neuer), PC auswählen und den angezeigten Code eingeben.

Handy und PC müssen im selben WLAN sein, nicht im Gastnetz. Fenster, die als Administrator laufen,
lassen sich nur steuern, wenn auch `WlanTouchpad.exe` als Administrator läuft.

## Sicherheit
Ohne den Kopplungscode nimmt der PC keine Eingaben an. Jede Nachricht ist signiert (HMAC-SHA256), aber nicht
verschlüsselt. Port 47800 (TCP und UDP) nicht ins Internet freigeben. Details: [docs/PROTOCOL.md](docs/PROTOCOL.md)

## Bauen
GitHub Actions baut bei jedem Push beide Apps (Artefakte des Laufs). Ein Tag wie `v1.1` erzeugt zusätzlich ein Release. Lokal:

    dotnet publish windows -c Release -r win-x64 --self-contained false -p:PublishSingleFile=true -o fertig
    cd android && gradle testReleaseUnitTest assembleRelease   # JDK 17, Android SDK 34, Gradle 8.7
