---
type: Article
title: "Software license expired"
description: "Restore access when an application reports an expired license."
tags: [software, license, access]
language: en
audience: internal
status: stable
verified:
  - {by: "human:anna", at: "2026-11-20T09:00:00Z"}
stale_after: 2027-12-31T00:00:00Z
---

An application can suddenly report an expired license and refuse to start. The fix is usually a renewal or reassignment of the seat.

## Symptoms

- A dialog says "License expired" or "No valid license found".
- The application opens in read-only or trial mode.
- The problem started on the first day of a new month.

## Cause

The license term ended, the seat was released automatically because it was unused for a long time, or the license server cannot be reached from the current network.

## Fix

1. Check that the device is connected to the company network or the VPN.
2. Sign out of the application and sign in again to refresh the license.
3. Restart the application and open the about dialog to check the license status.
4. If the status stays expired, open a ticket and name the application and your username.

## Notes

Support staff: check the license portal for the user's seat and its end date. Reassign a released seat or ask the budget owner to approve a renewal before ordering. Confirm that the license server is reachable from the user's network, and note the renewal date in the ticket. Do not copy license keys into tickets.
