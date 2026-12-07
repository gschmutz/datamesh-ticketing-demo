---
type: Article
title: "Alter VPN-Client (ausser Betrieb)"
description: "Der alte VPN-Client ist ausser Betrieb; verwenden Sie stattdessen die aktuelle VPN-Anleitung."
tags: [vpn, access, legacy]
language: de
audience: internal
status: deprecated
verified:
  - {by: "human:anna", at: "2026-11-20T09:00:00Z"}
stale_after: 2027-12-31T00:00:00Z
superseded_by: /de/access/vpn-login-fails
---

Der alte VPN-Client wurde ausser Betrieb genommen und wird nicht mehr unterstützt. Dieser Artikel bleibt nur bestehen, damit alte Verweise noch funktionieren. Aktuelle Anleitungen finden Sie unter [VPN-Anmeldung schlägt fehl](/de/access/vpn-login-fails.md).

## Symptome

- Der alte Client startet, meldet aber am aktuellen Gateway "Connection timed out".
- Das Installationsprogramm warnt, dass die Software nicht mehr gewartet wird.
- Die Anmeldung funktioniert nur auf Geräten mit dem alten Konfigurationsprofil.

## Ursache

Das Gateway akzeptiert die vom alten Client verwendete Protokollversion nicht mehr. Mit der Ausserbetriebnahme endeten auch die Sicherheitsupdates, daher darf der Client nicht mehr verwendet werden.

## Lösung

1. Deinstallieren Sie den alten VPN-Client vom Gerät.
2. Installieren Sie den aktuellen VPN-Client aus dem Software-Portal.
3. Melden Sie sich mit Ihrem normalen Konto und einem Einmalcode an.
4. Schlägt die Anmeldung fehl, folgen Sie der Anleitung [VPN-Anmeldung schlägt fehl](/de/access/vpn-login-fails.md).

## Hinweise

Für den Support: Aktivieren Sie das alte Protokoll am Gateway nicht wieder, auch nicht vorübergehend. Entfernen Sie übrig gebliebene Konfigurationsprofile von verwalteten Geräten und schliessen Sie zugehörige Tickets mit einem Verweis auf den aktuellen Artikel.
