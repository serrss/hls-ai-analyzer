# Security

A stream can play perfectly and still give its key to anyone. The security checks run every time and need no option:

```sh
hls-analyzer --no-ai https://example.com/master.m3u8
```

They are passive. They look at the playlists, keys and answers that the analysis loads anyway, send no extra request, and try no password. A message never repeats a secret that it found.

Four things are wrong in this playlist. It comes from `https://example.com/movie/720p.m3u8`, at 15:00 UTC on December 24, 2026:

```text
#EXTM3U
#EXT-X-VERSION:3
#EXT-X-TARGETDURATION:6
#EXT-X-KEY:METHOD=AES-128,URI="http://keys.example.com/movie/1.key"
#EXTINF:6,
1.ts?Expires=1798120800&Signature=Q2xvdWRGcm9udA__
#EXTINF:6,
http://10.0.12.7/movie/2.ts
#EXT-X-ENDLIST
```

```text
WARNING  SEC_KEY_OVER_HTTP    line 4
WARNING  SEC_TOKEN_EXPIRED    line 6
WARNING  SEC_MIXED_CONTENT    line 8
WARNING  SEC_PRIVATE_ADDRESS  line 8
```

The key travels in the open, so whoever sees it on the way can decrypt the video. The token in line 6 expired an hour earlier. And line 8 is an address in somebody's internal network, over plain http: viewers can't load it, but now they know it.

None of the findings is an error, because a stream with them can still play. So the exit code stays 0, unless you ask for more with [`--fail-on warning`](reports.md#exit-codes).

## See what a stranger gets

Run the analyzer from outside of your network and without `--header`. Then it has no cookie and no login, and what it can load, everybody can.

**The key.** With AES-128, everybody may have the segments, as long as the key stays behind a login. `SEC_KEY_PUBLIC` means that the key came without a token or a cookie.

**The token.** Take an address with a token that has expired, and check it:

```sh
hls-analyzer --no-ai 'https://example.com/master.m3u8?Expires=1700000000&Signature=...'
```

Exit code 3 and `HTTP 403` are the good answer. If the playlist still comes, you get `SEC_TOKEN_NOT_ENFORCED`: the token has expired, and the server let it in anyway.

With `--header`, the analyzer sees what a viewer with a login sees, so it leaves out these two findings.

## What to do about it

### Keys

RFC 8216 asks for TLS together with a login or a session token when a key is delivered.

| Finding | What helps |
|---|---|
| `SEC_KEY_PUBLIC` | Give out the key only with a valid session or a signed address. |
| `SEC_KEY_OVER_HTTP` | Serve the key over https. |
| `SEC_KEY_IN_PLAYLIST` | Put the key behind an address of its own. Inside the playlist, it protects nothing. |
| `SEC_KEY_CACHEABLE` | Send `Cache-Control: no-store` with the key, so that no shared cache hands it to others. |
| `SEC_KEY_IV_REUSED` | Leave out `IV`, and players use the media sequence number. Or change it with each segment. |
| `SEC_VARIANTS_PARTLY_ENCRYPTED` | Encrypt all qualities. One that is open is enough to get around the others. |
| `SEC_PARTLY_ENCRYPTED` | Nothing, if the open segments are ads. |

### Tokens and cookies

| Finding | What helps |
|---|---|
| `SEC_TOKEN_NOT_ENFORCED` | Turn on the check of tokens for this path at the CDN. |
| `SEC_TOKEN_EXPIRED` | Keep playlists in the cache for less time than their tokens are valid. |
| `SEC_TOKEN_LONG_LIVED` | Sign for the length of the program and a pause, not for weeks. |
| `SEC_COOKIE_NOT_PROTECTED` | Set `Secure` and `HttpOnly` for cookies that give access. |
| `SEC_CORS_WILDCARD_CREDENTIALS` | Name the websites that may play the stream. With `*`, browsers refuse to send cookies. |

The expiry is read from the tokens of Akamai and CloudFront, from signed addresses of AWS and Google Cloud, from JSON Web Tokens, and from `expires=`, `expiry=` or `exp=` in an address.

### The way to the viewer

| Finding | What helps |
|---|---|
| `SEC_PLAYLIST_OVER_HTTP` | Serve playlists over https. Over http, somebody in between can change what plays. |
| `SEC_MIXED_CONTENT` | Use https for everything that an https playlist names. |
| `SEC_REDIRECT_TO_HTTP` | Correct the redirect. A server behind a proxy that ends TLS may think that it was asked over http. |
| `SEC_CERT_EXPIRES_SOON` | Renew the certificate. It ends within 14 days. |

### What the playlist gives away

| Finding | What helps |
|---|---|
| `SEC_SECRET_IN_PLAYLIST` | Remove it, and replace the secret. Everybody who played the stream may have it. |
| `SEC_PASSWORD_IN_URL` | Remove `user:password@` from the address, and change the password. |
| `SEC_PRIVATE_ADDRESS` | Find out why the packager writes internal names. Viewers can't load them. |
| `SEC_DANGEROUS_SCHEME` | Find out who wrote the line. Attackers use `file:` or `concat:` to make a player or a media server read local files. |

## Only the security findings

`jq` picks them out of the JSON report:

```sh
hls-analyzer --no-ai -q -f json https://example.com/master.m3u8 > report.json
jq -r '.findings[] | select(.code | startswith("SEC_")) | "\(.severity)  \(.code)  line \(.line // "-")"' report.json
```

The other way round, `--ignore 'SEC_*'` leaves them out.

## What they can't see

It's a first look and doesn't replace a security review. The checks don't try to break in, and they know nothing about accounts, countries or the number of devices. For encrypted samples and license systems, see [DRM](drm.md).

The analyzer is careful itself with streams that you don't trust: a public playlist can't make it read your files or reach your internal network. [How it works](how-it-works.md#safety-with-untrusted-streams) lists what it does about that. And before you send a report to somebody else, [`--redact`](options.md#options) replaces the tokens that it recognizes.
