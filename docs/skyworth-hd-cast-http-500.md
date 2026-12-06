# Skyworth HD Cast descriptor returns HTTP 500

## Status on 2026-12-06

HD Cast discovery remains unresolved on the tested Skyworth/Coocaa `7AA49_P3D`
TV (Android 9, firmware build `20250102`). The installed casting engine was
`com.tianci.de` version `V10.4.3(2606231633)`.

Wuming's Linux desktop logged `RetrieveRemoteDescriptors` warnings when Cling
fetched the TV's HD Cast UPnP descriptor. The TV advertised two independent
MediaRenderer identities at the same LAN address. Their SSDP USNs ended in
`-HD-CAST-dmr` and `-dmr`, respectively. Match the identity and current SSDP
`LOCATION` on each retest, since ports can change after a restart.

| Check | HD Cast | Regular DLNA |
| --- | --- | --- |
| Before service restart | Port `1378`, HTTP 500 | Port `2038`, HTTP 200 |
| After service restart | Port `1858`, HTTP 500 | Port `2038`, HTTP 200 |
| After the TV's one-click repair | Port `1942`, HTTP 500 (`text/html`) | Port `1686`, HTTP 200 (`text/xml`) |

The original HD Cast descriptor returned HTTP 500 both through the desktop proxy
and on a direct request. After repair, a fresh SSDP search and direct GET still
reproduced the error before any media was sent.

## TV logs and repair attempts

- A controlled direct GET to the HD Cast descriptor triggered the TV process's
  `SKYWORTH-DLNA` log `BusinessAuthenCheck,type=1, cfgOption=0x04`, followed by
  a lookup of the UPC key. The successful DLNA control did not emit that event.
  The check recurred after one-click repair. The available logs give no check
  result or reason for the HTTP error. Whether the firmware is rejecting an
  ordinary UPnP client by design or encountering a defect remains open.
- The TV advertised a restart action, `com.geniusgithub.restart.engine`, on
  `com.tianci.de/com.geniusgithub.mediarender.service.MediaRenderService`. The
  service's start counter advanced after the action. Rediscovery found the same
  HD Cast identity on a new port with the same HTTP error.
- The TV's built-in casting diagnostic reported normal network, casting settings,
  and service status, and reported that the installed version was current. The
  one-click repair ran and returned to the casting home screen. Rediscovery and
  HTTP checks showed that the repair left the HD Cast descriptor failing.

## Workaround and next investigation

In Wuming for Linux, choose the receiver whose name ends in `-DLNA` from
**Cast to TV**, then select **Send video**. This route was verified from the
installed private desktop build before one-click repair. The TV's playback
position advanced and the relay received media requests. The test stream was
stopped afterward. After repair, the regular receiver's descriptor was verified
again. Playback was last verified before the repair.

To resume, use the current SSDP locations for both identities and collect a
short TV log around each descriptor GET. Compare the failing request with a
legitimate HD Cast session from a vendor-supported sender, if one is available.
The missing evidence is whether that sender can use the same receiver and
whether the TV logs expose an explicit check result. A working ordinary DLNA
session provides a control for Wuming discovery and media playback.
