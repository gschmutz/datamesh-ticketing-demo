---
type: Article
title: "WLAN bricht in Sitzungszimmern ab"
description: "Schwaches oder abbrechendes WLAN in Sitzungszimmern analysieren."
tags: [wifi, network, meeting-room]
language: de
audience: internal
status: stable
verified:
  - {by: "human:anna", at: "2026-11-20T09:00:00Z"}
stale_after: 2027-12-31T00:00:00Z
---

Das WLAN in Sitzungszimmern kann langsam werden oder abbrechen, wenn viele Personen gleichzeitig teilnehmen. Meist liegt es an der Abdeckung oder am gewählten Netzwerk.

## Symptome

- Videoanrufe frieren nach zehn bis zwanzig Minuten ein oder brechen ab.
- Der Laptop zeigt volle Signalstärke an, aber Seiten laden nicht.
- Geräte trennen sich, wenn eine grosse Gruppe den Raum betritt.

## Ursache

Häufige Ursachen sind zu viele Clients an einem Access Point, ein Laptop, der an einem weit entfernten Access Point festhält, ein Gastnetz mit begrenzter Bandbreite oder ein störendes Gerät in der Nähe.

## Lösung

1. Bitten Sie die Nutzenden, sich mit dem Mitarbeitendennetz und nicht mit dem Gastnetz zu verbinden.
2. Schalten Sie das WLAN am Gerät aus und wieder ein, damit es den nächsten Access Point wählt.
3. Entfernen Sie sich von Wänden aus Metall oder Glas, wenn das Signal schwach ist.
4. Nutzen Sie für wichtige Anrufe die kabelgebundene Dockingstation im Raum.
5. Eröffnen Sie ein Ticket mit Raumname, Zeit und betroffenen Geräten, wenn das Problem wiederkehrt.

## Hinweise

Für den Support: Suchen Sie im Controller den Access Point des Raums und prüfen Sie Clientzahl, Kanalauslastung sowie "Connection timed out"- oder Deauthentifizierungs-Ereignisse zum gemeldeten Zeitpunkt. Über 40 Clients oder eine Kanalauslastung über 70 Prozent rechtfertigen eine Kapazitätsprüfung. Ändern Sie Funkeinstellungen nicht ohne das Netzwerkteam.
