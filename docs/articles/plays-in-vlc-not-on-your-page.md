<!-- {"date": "2026-12-26", "about": "A stream plays in VLC, in an app and in Safari, and stays black on your own web page. Eight mistakes in the headers of a server, what hls.js and Chrome say about each, and how to find them with curl."} -->

# It plays in VLC, but not on your web page

The stream plays in VLC and in the app. curl gets every file. On the web page, the same address gives you a black rectangle, and the player reports a network error.

There may be nothing wrong with the stream or with the network. A browser doesn't let a page read files from another server unless that server allows it. The rule is called CORS, and it is a rule for browsers. VLC and curl don't know it, so they never show this problem. The playlist doesn't, either: the permission is in the headers of the answers.

It may even play in Safari, on the very same page. [The player of the browser](#the-player-of-the-browser) has other rules than one written in JavaScript.

## The player can't tell you

For this page, one small stream was put on servers with eight different mistakes, and played with [hls.js](https://github.com/video-dev/hls.js) 1.7.5 in Chrome on `https://www.example.com`:

| What the server does | What hls.js reports | It gives up |
|---|---|---|
| It allows nobody | `manifestLoadError`, status 0 | at once |
| It has the permission twice | `manifestLoadError`, status 0 | at once |
| It names two sites in one line | `manifestLoadError`, status 0 | at once |
| It allows another site | `manifestLoadError`, status 0 | at once |
| It has `http`, and the page has `https` | `manifestLoadError`, status 0 | at once |
| Only the server of the subtitles allows nobody | `subtitleTrackLoadError`, status 0 | after 4 seconds |
| Only the server of the key allows nobody | `keyLoadError`, status 0 | after 9 seconds |
| Only the server of the segments allows nobody | `fragLoadError`, status 0 | after 32 seconds |

Status 0 means that there was no answer the player may see. It says the same, word for word, when the server is down, because browsers hide the reason from scripts on purpose. So the logs of your player are full of network errors, and none of them says "permission".

The last two are the unpleasant ones. The playlist loads, the player knows how long the film is, and then it tries the first segment seven times. The viewer looks at a spinner for half a minute.

Even subtitles can stop a film. Pictures and sound are fine, but hls.js doesn't go on without the subtitles that it shows. Here they were the default (`DEFAULT=YES`). If they aren't, everything works until a viewer turns them on.

The browser does tell you, only not the player. Open the developer tools and look into the console:

```text
Access to XMLHttpRequest at 'https://cdn.example.com/film.m3u8' from origin
'https://www.example.com' has been blocked by CORS policy: No
'Access-Control-Allow-Origin' header is present on the requested resource.
```

## Ask like a browser

A browser says which page it is asking for, in the header `Origin`. Do the same with curl, and look for the permission in the answer:

```sh
curl -s -o /dev/null -D - -H "Origin: https://www.example.com" https://cdn.example.com/film.m3u8 | grep -i access-control
```

It has to be exactly one line, with `*` or with the address of your page:

| Answer | |
|---|---|
| `access-control-allow-origin: *` | Every page may load it. |
| `access-control-allow-origin: https://www.example.com` | Your page may. Read on about caches. |
| nothing | No page may. |
| `access-control-allow-origin: https://shop.example.com` | Only that page may, and not yours. |
| two lines, or two addresses in one line | Nobody may, even if one of them is right. |

Two lines usually mean that both the origin server and the CDN add the header. Each of them looks right on its own.

Opening the address in a new tab proves nothing. That isn't a page that reads a file of another server, so the rule doesn't apply.

## Ask every server

The playlist, the segments and the key often come from different servers, and each has to allow your page. The addresses are in the media playlist:

```sh
curl -s https://cdn.example.com/film.m3u8 | grep -oE 'https?://[^/"]+' | sort -u
```

Ask each of them for a file that it really has. An answer with 404 often has other headers than one with 200.

If one of them begins with `http://`, look no further. A player in JavaScript can't load it on a page with `https`, whatever the headers say.

## When it works for one site and not for the other

Some servers don't send `*`. They repeat the address of the page that asks. That is right, until there is a cache in front of them: the first page that asks decides what is stored, and the next page gets the permission of the other one. It works on the shop and not on the main site, an hour later it is the other way round, and with `curl -H "Origin: …"` you get whatever is in the cache.

The answer needs `Vary: Origin` then. It tells the cache to keep one copy for each page.

## The player of the browser

Safari and Chrome can play HLS without hls.js, when the page gives the address to a `<video>` element. That can hide the problem, and it can add another one. In Chrome 159:

| Where the files are | `<video src="…">` | `<video crossorigin src="…">` |
|---|---|---|
| All on one server, which allows nobody | plays | doesn't play |
| On two servers, and both allow every page | doesn't play | plays |
| On two servers, and one allows nobody | doesn't play | doesn't play |

The second row is the surprise. Every header is right, and Chrome still refuses segments from another server than the one with the playlist. Without `crossorigin`, there is not a word about it in the console, either.

With the attribute, Chrome asks for the permission like hls.js does, and says so when it is missing. If your page uses the player of the browser, set `crossorigin`, and the rest of this page applies to it, too.

## What to set

- **`Access-Control-Allow-Origin: *`** on playlists, segments, keys and subtitles. It allows pages to read files that everybody can download anyway, and it is the same for everyone, so caches can't mix it up.
- **Your address and `Vary: Origin`**, with `Access-Control-Allow-Credentials: true`, if the player sends cookies. Browsers don't accept `*` for those.
- **In one place.** Let either the origin server or the CDN do it, and not both.

A player that sends a header of its own, such as `Authorization`, needs more. The browser then asks with an `OPTIONS` request first, and the server has to allow that header, too.

## Let a program do it

The analyzer reads the playlists, finds every server in them and asks each one like a browser does:

```sh
hls-analyzer --no-ai --origin https://www.example.com https://cdn.example.com/film.m3u8
```

```text
ERROR    CORS_BLOCKED  film.m3u8:7
         Browsers don't let a page on https://www.example.com load the
         segments from https://media.example.com: the answer has no
         Access-Control-Allow-Origin. (Fetch standard, CORS check)
```

It named the right server and the right reason for all eight mistakes above, and had nothing to say about the same stream with `*`. In a CI job, it stops a change of the CDN that would take the picture from your page. [Where a stream plays](../players.md#on-a-web-page) has the details.

If the servers allow everything and the picture is still black, the browser may not know the format. HEVC plays in some browsers only, and hls.js doesn't play Dolby Digital Plus in MPEG-TS at all. [This page](https://hls-ai-analyzer.com/players) looks that up for your stream.
