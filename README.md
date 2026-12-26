# Cheat Recorder

A server-side Fabric mod that records every player, all the time, as
[Flashback](https://modrinth.com/mod/flashback) replays. When you suspect someone of cheating, open
their recording and watch what they did, from their eyes or from anywhere around them.

Only the server needs it, with Fabric API. Players join with plain Minecraft and see nothing of it.

Minecraft 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2, 26.3 and 26.4.

## Watching a recording

1. Take the file from the server: `recordings/players/NAME/DATE.zip`. The newest one appears when the
   player leaves, or after an hour.
2. Put it in `flashback/replays` in your own Minecraft folder and open it with Flashback, on the same
   Minecraft version as the server.

Moments worth looking at are marked on Flashback's timeline, and listed with time and place in
`moments.txt` next to the recordings:

| Color | Mark | What it can mean |
| --- | --- | --- |
| red | Hit NAME from too far away | reach |
| red | Floating in the air | flying |
| red | Moved too fast | speed, teleporting |
| red | Moved through blocks | noclip |
| orange | Attacked NAME, Killed NAME, Killed by NAME, Died | look for aim that snaps to players |
| blue | Mined diamond ore, Mined ancient debris | x-ray, if they dug straight to it |

A mark is a reason to look, not proof: a bad connection can cause the red ones too. Nobody is ever
kicked or banned by this mod.

## Settings

`config/cheat-recorder.json`, read when the server starts:

| Setting | Default | |
| --- | --- | --- |
| `minutesPerRecording` | 60 | a new file is started after this long |
| `keepDays` | 7 | older recordings are deleted; 0 = never |
| `maxGigabytes` | 20 | the oldest are deleted once all together are bigger; 0 = no limit |
| `recordOperators` | true | |
| `tellOperators` | false | chat messages to operators when recordings start and end |
| `reachLeeway` | 0.5 | extra blocks a hit may come from before it's marked |

Good to know:

- Recordings also show the players and mobs around the one being recorded, as far as the server's view
  distance.
- If the server crashes, up to the last five minutes are lost.
- With `allow-flight=true` in `server.properties` the game doesn't check for flying, so neither does this.
- Recordings are also made room for when the disk has less than 3 GB left.

## How it works

The recording itself is done by [ServerReplay](https://github.com/senseiwells/ServerReplay) by senseiwells
(MIT), which is inside the jar together with Fabric Language Kotlin. Its `/replay` commands work too. The
settings of it that Cheat Recorder needs are put back in `config/server-replay/config.json` at every start.

## Building

`./gradlew build` builds a jar for every Minecraft version into `versions/<mc>/build/libs` (JDK 25).
`tests/live_server.py` plays an honest and a cheating player on a real server; how to run it is at the top
of the file. Every merge to `main` publishes a release with all jars and `builds.json`.

## License

GPL-3.0-or-later. ServerReplay is MIT, see `LICENSE-ServerReplay`.
