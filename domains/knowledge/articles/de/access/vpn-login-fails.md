---
type: Article
title: "VPN-Anmeldung schlägt fehl"
description: "Behebung einer VPN-Anmeldung, die abgelehnt wird oder nie zustande kommt."
tags: [vpn, access, network]
language: de
audience: internal
status: stable
verified:
  - {by: "human:anna", at: "2026-11-20T09:00:00Z"}
stale_after: 2027-12-31T00:00:00Z
---

Mitarbeitende können sich manchmal nicht am Firmen-VPN anmelden, entweder weil die Zugangsdaten abgelehnt werden oder weil die Verbindung nie zustande kommt.

## Symptome

- Der Client zeigt nach langem Warten "Connection timed out" an.
- Die Meldung "Authentication failed" erscheint, obwohl das Passwort stimmt.
- Der Tunnel wird aufgebaut und bricht nach wenigen Sekunden wieder ab.

## Ursache

Meist liegt es an einem abgelaufenen Passwort, einem nach mehreren Fehlversuchen gesperrten Konto, einer falschen Systemzeit, die den Einmalcode ungültig macht, oder an einem im aktuellen Netzwerk blockierten ausgehenden Port.

## Lösung

1. Prüfen Sie, ob Datum und Uhrzeit des Geräts automatisch eingestellt sind.
2. Öffnen Sie das Self-Service-Portal und kontrollieren Sie, ob das Passwort noch gültig ist.
3. Versuchen Sie es in einem anderen Netzwerk, zum Beispiel über einen mobilen Hotspot, um einen blockierten Port auszuschliessen.
4. Starten Sie den VPN-Client neu und melden Sie sich mit einem frischen Einmalcode erneut an.
5. Besteht das Problem weiterhin, eröffnen Sie ein Ticket mit dem genauen Fehlertext und der Uhrzeit des Versuchs.

## Hinweise

Für den Support: Suchen Sie den Benutzer im Verzeichnis und entsperren Sie das Konto, nachdem Sie die Identität des Anrufers geprüft haben. Prüfen Sie das Log des VPN-Gateways auf abgelehnte Token oder wiederholte "Connection timed out"-Zeilen. Der zweite Faktor wird nur mit Genehmigung der vorgesetzten Person zurückgesetzt.
