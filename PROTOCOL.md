# ERV protocol, version 1

Plugin messages on `erv:voice`, both ways. The first byte says what follows:

- `0`: one JSON object, UTF-8
- `1`: audio, Opus, 48 kHz, mono, 20 ms a frame

## Client to server

| Message | Meaning |
| --- | --- |
| `{"t":"who"}` | Sent on joining and in every new world: no answer means the server has no ERV. |
| `{"t":"join"}` | Voice chat on. |
| `{"t":"leave"}` | Voice chat off. |
| `{"t":"ping"}` | Answered with `{"t":"pong"}`. Every 5 s; no answer for 12 s and the client joins again. |
| `{"t":"group-new","n":"<name>","p":"<password or empty>","y":"normal"}` | Make a group and join it. Type `normal`, `open` or `isolated`. |
| `{"t":"group-join","id":"<uuid>","p":"<password or empty>"}` | Join a group. |
| `{"t":"group-leave"}` | Leave it. |
| audio | `[seq u16][opus]` |

## Server to client

| Message | Meaning |
| --- | --- |
| `{"t":"erv","v":1,"id":"<hex>"}` | ERV is here. The id is new for every connection to a server, so a proxy switch joins again. |
| `{"t":"off"}` | Simple Voice Chat stopped. |
| `{"t":"hello","you":"<name>","range":48,"peers":[],"hb":1}` | Answer to `join`. |
| `{"t":"join","i":3,"n":"<name>"}` | Voice 3 is this player. A name starting with `#` is another plugin's sound, not a player. |
| `{"t":"leave","i":3}` | Voice 3 has not been heard for a minute. |
| `{"t":"at","i":3,"x":0,"y":64,"z":0,"d":48}` | Where voice 3 comes from and how far it carries. |
| `{"t":"at","i":3,"c":1}` | Voice 3 is centred (groups). |
| `{"t":"groups","on":true,"list":[...]}` | All groups, after `hello` and whenever they change. `on`: this player may make and join them. |
| `{"t":"group"}` | Answer to a `group-` message: done. With `"e"` it was not: `wrong` (password), `wait` (too many tries), `gone`, `name`, `password` (not a valid one), `denied`. |
| audio | `[voice u16][seq u16][opus]` |

A group in the list: `{"id":"<uuid>","n":"<name>","y":"normal","p":1,"in":1,"m":["<player>"],"c":1}`. `p` only with a password, `in` only on the player's own, `m` at most 12 names, `c` how many there are. Hidden groups are left out.
