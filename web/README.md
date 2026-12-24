# The checks as a JavaScript module

`hls-checker.js` is the part of the analyzer that needs only the text of playlists, for web pages and Node. It is compiled from the same Java classes with [TeaVM](https://teavm.org), so it says exactly what the command line says. [hls-ai-analyzer.com](https://hls-ai-analyzer.com/check) runs on it, and each [release](https://github.com/serrss/hls-ai-analyzer/releases/latest) has the file.

**[How to use it](../docs/javascript.md)** is in the documentation, and the types are in [`hls-checker.d.ts`](hls-checker.d.ts).

## Build it

With Java 17 and Maven, from the root of the repository:

```sh
mvn install -DskipTests          # the analyzer, for the local Maven repository
mvn -f web/pom.xml package       # writes web/target/hls-checker.js
node --test web/test/*.test.mjs  # needs Node 22
```

`parity.test.mjs` breaks the sample playlists in thousands of ways and compares the module's reports and corrections with those of the Java classes. If it fails after a change, the new code probably uses a part of the Java library that TeaVM does differently. Two examples are in `playlist/Text.java` and `Uris.parse`.

The file contains parts of TeaVM's class library, which is under the Apache License 2.0 like the analyzer.
