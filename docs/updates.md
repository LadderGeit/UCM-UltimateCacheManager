# Updates and the usage count

**Updates.** Every time it opens, and every six hours while it stays open, the
app reads `https://updates.laddergoat.dev/ucm/latest.json` and the home screen
says when a newer version exists. Settings, Updates can switch that off, and
Check now asks whenever you choose. Update - on the home screen or in Settings,
the same flow - then has the engine fetch the new installer
(`updates.download`, `Updater`), check it against the SHA-256
in the feed and hand it to the shell, which closes: a script waits for the app
and its engine to be gone, runs the installer and opens the app again — the
restart is the mechanism, because Windows cannot replace a running program.
Run from a checkout rather than an installed copy, it opens the download in a
browser instead.

**The usage count.** So it is known how many people use UCM, an installed copy
says so once a day at most, as it starts (`update/UsageCount.java`). It sends
one request to `https://laddergoat.dev/api/ucm/usage` whose whole body is two
yes-or-no answers:

```json
{"first": false, "month": true}
```

`first` is whether this install has never been counted before, `month` whether
this is its first count this calendar month. Nothing else goes: no id, no
version, no paths or settings, and the user agent is just `UltimateCacheManager`.
The server adds one to that day's totals - runs, new installs, installs new this
month - and keeps neither the request nor the address it came from. On this
machine UCM remembers only the last day it was counted and that it has been,
in its preferences (`Prefs.usage()`), and only once the server has answered, so
a count that did not arrive is sent at the next start instead of being lost.

It is always on in an installed copy. A checkout, the tests and scripted runs
are never counted: the installed app is the only thing that starts the engine
with `-Ducm.usage=on`. `UsageCountTests` checks the body, the headers and when
a count is due against a stand-in server.
