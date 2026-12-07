---
type: Article
title: "VPN login fails"
description: "Fix a VPN login that is rejected or never completes."
tags: [vpn, access, network]
language: en
audience: internal
status: stable
verified:
  - {by: "human:anna", at: "2026-11-20T09:00:00Z"}
stale_after: 2027-12-31T00:00:00Z
---

Employees sometimes cannot sign in to the company VPN, either because the credentials are rejected or because the connection never completes.

## Symptoms

- The client shows "Connection timed out" after a long wait.
- The message "Authentication failed" appears although the password is correct.
- The tunnel connects and drops again after a few seconds.

## Cause

The usual causes are an expired password, an account locked after repeated failures, a wrong system clock that invalidates the one-time code, or an outbound port blocked on the current network.

## Fix

1. Check that the date and time of the device are set automatically.
2. Open the self-service portal and confirm the password has not expired.
3. Try another network, for example a mobile hotspot, to rule out a blocked port.
4. Restart the VPN client and sign in again with a fresh one-time code.
5. If it still fails, open a ticket and include the exact error text and the time of the attempt.

## Notes

Support staff: look up the user in the directory and unlock the account after verifying the caller's identity. Check the VPN gateway log for rejected token entries or repeated "Connection timed out" lines. Reset the second-factor enrolment only with manager approval.
