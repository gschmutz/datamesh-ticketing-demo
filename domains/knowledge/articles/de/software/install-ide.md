---
type: Article
title: "Entwicklungsumgebung installieren"
description: "Entwurf der Schritte zur Installation der Standard-Entwicklungsumgebung."
tags: [software, install, development]
language: de
audience: internal
status: draft
---

Dieser Entwurf beschreibt, wie die Standard-Entwicklungsumgebung auf einem Firmenlaptop installiert wird. Er wurde noch nicht geprüft und kann sich ändern.

## Symptome

- Das Software-Portal listet die Entwicklungsumgebung nicht auf.
- Das Installationsprogramm bricht mit "Installation failed" ab oder verlangt Administratorrechte.
- Beim ersten Start werden fehlende Komponenten gemeldet.

## Ursache

Standardbenutzer haben keine Installationsrechte, und das Paket wird nur Mitgliedern der Entwicklungsgruppe angeboten. Fehlende Komponenten stammen meist von einem unterbrochenen Download.

## Lösung

1. Prüfen Sie, ob Ihr Konto in der Entwicklungsgruppe ist; falls nicht, beantragen Sie dies über ein Ticket.
2. Öffnen Sie das Software-Portal und suchen Sie nach der Entwicklungsumgebung.
3. Starten Sie die Installation und warten Sie, bis sie abgeschlossen ist, ohne das Fenster zu schliessen.
4. Starten Sie den Laptop neu und öffnen Sie die Anwendung einmal, um die Ersteinrichtung abzuschliessen.
5. Melden Sie sich mit Ihrem Firmenkonto an, um die Lizenz zu aktivieren.

## Hinweise

Entwurf: Der genaue Paketname und die Lizenzgruppe müssen noch bestätigt werden. Der Support soll keine lokalen Administratorrechte als Abkürzung vergeben. Plugins werden pro Team installiert und sind hier nicht Thema.
