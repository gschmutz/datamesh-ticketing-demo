---
type: Article
title: "Install the development environment"
description: "Draft steps for installing the standard development environment."
tags: [software, install, development]
language: en
audience: internal
status: draft
---

This draft describes how to install the standard development environment on a company laptop. It has not been verified yet and may change.

## Symptoms

- The software portal does not list the development environment.
- The installer stops with "Installation failed" or asks for administrator rights.
- The first start reports missing components.

## Cause

Standard users have no installation rights, and the package is only offered to members of the development group. Missing components usually come from an interrupted download.

## Fix

1. Check that your account is in the development group; if not, request it through a ticket.
2. Open the software portal and search for the development environment.
3. Start the installation and wait until it finishes without closing the window.
4. Restart the laptop and open the application once to complete the first-time setup.
5. Sign in with your company account to activate the license.

## Notes

Draft: the exact package name and the licence group still have to be confirmed. Support staff should not grant local administrator rights as a shortcut. Plugins are installed per team and are out of scope here.
