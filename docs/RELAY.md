# Myst relay (always-on box)

A relay is a small program you leave running on something that is always on and plugged in: a mini PC, Raspberry Pi,
an OpenWrt-class router that can run Java, a NAS or a spare computer. It forwards Myst's encrypted packets between the
phones on its network. It cannot read them: it has no channel key and never decrypts. Nothing is stored; the only output is
a count line ("3 nearby, 120 received, 118 passed on").

Why use one:
- Range and reliability: phones talk through the relay instead of only directly to each other.
- Wi-Fi networks that block phones from seeing each other ("AP/client isolation") still allow phone-to-router traffic, so a relay on the router makes them work.
- It works with no internet at all. Without `--bridge` it only talks to private/link-local addresses.

## Run
    tools/relay/build.sh                    # needs a JDK 11+, produces tools/relay/myst-relay.jar
    java -jar tools/relay/myst-relay.jar    # offline relay on UDP 47770
See `tools/relay/myst-relay.service` for a systemd unit. A phone can also be a relay (PEOPLE > Relay only); that is the easiest way to try it.

## Optional: link two sites over the internet
Two relays at different places can share one mesh (for example two offline sites that want to talk). This is OFF unless you configure it, and it exists only in the relay program, never in the phone app.

    java -jar myst-relay.jar --generate-key > bridge.key         # once; copy the SAME file to both relays
    # relay A:
    java -jar myst-relay.jar --bridge siteB.example.org:47771 --bridge-key-file bridge.key
    # relay B:
    java -jar myst-relay.jar --bridge siteA.example.org:47771 --bridge-key-file bridge.key

Forward UDP 47771 to the relay on at least one side (both sides send keep-alives, so a NAT on the other side is fine).
What this exposes: each relay's public IP address to the other, and the size and timing of packets, to anyone watching the network. It does not expose message or voice content, the channel, or who is talking, because everything crossing the bridge is already end-to-end encrypted with the channel key. The bridge key only stops strangers from injecting junk packets; it is not what protects your conversations. Voice over the internet adds delay and may stutter; chat is fine.
Up to 7 hops are allowed for chat (3 for voice); the bridge counts as a hop.

## Limits
- Untested on real routers/phones; tested with simulated sites on loopback.
- Most consumer routers cannot run Java. Use a small computer next to the router, or a phone in relay mode.
- If the relay is the only thing connecting two groups and it goes down, they are cut off.
