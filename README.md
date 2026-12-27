# ERV (EaglercraftRankedVoicechat)

A Paper plugin that connects [Eaglercraft Ranked](https://eaglercraftranked.com) voice chat to
[Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat), so browser players and Java players can talk to each other.

Paper 1.21 - 1.21.11 and 26.x, Java 21 or newer. Players need Eaglercraft Ranked 26.2, version 2.1.7 or newer.

## Install

1. Install Simple Voice Chat and make sure it works.
2. Download the ERV jar from [Releases](https://github.com/starifiedmc/EaglercraftRankedVoicechat/releases), put it in `plugins` and restart.

No config and no extra port. Works behind Velocity, BungeeCord and EaglercraftX.

## Features

- Proximity voice both ways, using the range set in Simple Voice Chat
- Groups: list, create, join (with password) and leave. Follows `enable_groups` and `voicechat.groups`
- Uses the `voicechat.speak` and `voicechat.listen` permissions
- Also plays sounds other plugins send through Simple Voice Chat at a location or on an entity
- `/erv` lists who is in voice chat (permission `erv.admin`)

## Known issues

- Sounds sent to a single player (static channels) aren't heard
- Plugins that cancel `SoundPacketEvent` for one listener don't affect Eaglercraft Ranked players

## Building

Needs JDK 25. Run `fetch-libs.sh`, put the Simple Voice Chat Bukkit jar in `libs/`, then run `build.sh`.

The messages between the client and the plugin are in [PROTOCOL.md](PROTOCOL.md).
