---
type: Article
title: "Legacy VPN client (retired)"
description: "The old VPN client is retired; use the current VPN guide instead."
tags: [vpn, access, legacy]
language: en
audience: internal
status: deprecated
verified:
  - {by: "human:anna", at: "2026-11-20T09:00:00Z"}
stale_after: 2027-12-31T00:00:00Z
superseded_by: /en/access/vpn-login-fails
---

The legacy VPN client has been retired and is no longer supported. This article is kept only so that old references still resolve. For current instructions see [VPN login fails](/en/access/vpn-login-fails.md).

## Symptoms

- The old client starts but reports "Connection timed out" against the current gateway.
- The installer warns that the software is no longer maintained.
- Login works only on devices that still carry the old configuration profile.

## Cause

The gateway no longer accepts the protocol version used by the legacy client. Security fixes ended when the client was retired, so it must not be used.

## Fix

1. Uninstall the legacy VPN client from the device.
2. Install the current VPN client from the software portal.
3. Sign in with your normal account and a one-time code.
4. If the login fails, follow [VPN login fails](/en/access/vpn-login-fails.md).

## Notes

Support staff: do not re-enable the old protocol on the gateway, even temporarily. Remove leftover configuration profiles from managed devices and close related tickets with a reference to the current article.
