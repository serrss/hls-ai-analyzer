# DRM

Streams with FairPlay, Widevine or PlayReady need no extra option, and no key or license either. Only the samples are encrypted. Everything around them stays readable, so the analyzer

- reads what the playlist gives each system, a Widevine `pssh` box or a PlayReady header, and finds systems that ask for different keys,
- compares that with the segments: the key ID, the scheme (`cbcs` or `cenc`), and whether they are encrypted at all,
- still checks duration, bitrate, codecs, resolution and key frames.

A clear beginning before the encrypted part is recognized and isn't a mistake. Whether a license server answers is something only a player with a license can tell. To read a single key tag or a `pssh` box, use the [page on the website](https://hls-ai-analyzer.com/drm). It works in the browser and uploads nothing.

## Typical findings

| Finding | What happened |
|---|---|
| `DRM_KEY_IDS_DIFFER` | FairPlay, Widevine and PlayReady ask for different keys. The stream plays with one of them and stays black with another. |
| `DRM_KEY_ID_MISMATCH` | The segments were encrypted with another key than the playlist names, often after a change of the key. |
| `DRM_SCHEME_MISMATCH` | The playlist says `cbcs` and the media is `cenc`, or the other way round. Many devices can play only one of the two. |
| `DRM_MEDIA_NOT_ENCRYPTED` | The playlist promises encryption, and the media is clear. |

[All checks for DRM](CHECKS.md#drm-and-sample-encryption) are in the list. With AES-128 and no DRM, everything depends on who can load the key: [Security](security.md) has the checks for that.
