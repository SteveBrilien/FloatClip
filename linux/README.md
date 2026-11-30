# FloatClip Linux ARM64 / Direct-Reachable prototype

This branch validates the cross-platform sync core on Ubuntu 22.04 aarch64. It is intentionally **not** a relay and does not require LAN discovery. A configured unicast endpoint may be a physical LAN address, a Tailscale address, a future BondProxy/E2E punched address (`P2P`), or a manually supplied routable address.

Security boundary: an endpoint is only a route candidate. `DirectTcp` still requires possession of the existing 32-byte trusted relation token and uses the existing authenticated AES-GCM transport. Unknown endpoints/tokens are rejected. The current prototype uses explicit credential provisioning and therefore does **not** yet satisfy the final interactive pairing acceptance criterion.

Build and checks:

```sh
./linux/test-direct.sh
./linux/build.sh
```

User-local setup (does not start until credentials/config are ready):

```sh
./linux/install-user.sh
floatclip-linux-cli init ~/.local/share/floatclip
floatclip-linux-cli generate-peer-key ~/.local/share/floatclip
floatclip-linux-cli set-endpoint ~/.local/share/floatclip OrangePi 10.0.0.8:24582 P2P
floatclip-linux-cli diagnostics ~/.local/share/floatclip
floatclip-linux-cli probe ~/.local/share/floatclip 10.0.0.8:24582
```

`generate-peer-key` is for isolated prototype testing. For a real Android/Windows/Linux relationship the same trusted relation must be established by the future pairing flow; do not transmit `peer.key` over an unauthenticated channel.

The service is enabled for the graphical user session with `Restart=on-failure`; it is not started by the installer because an endpoint and valid peer credential must exist first. The launcher auto-discovers only the current user's local X11 socket and readable Xauthority file when LightDM/systemd did not import them. It does not use `xhost +` or weaken X server access.

X11 clipboard access is abstracted behind `ClipboardBackend`. The current backend supports **text and PNG images** and keeps a 100 ms fallback sampler so same-flavor clipboard changes are not missed. PNG transfers reuse the same bounded `floatclip-clip-v1` authenticated file channel as Android/Windows (8 MiB, validated dimensions/hash). Pre-existing text or images are never published on daemon startup.

Use `floatclip-linux-cli probe STATE_DIR IP:PORT` to measure an authenticated handshake plus encrypted-protocol RTT without relying on broadcast discovery. This is intended for LAN, Tailscale, and future BondProxy/E2E punched endpoints.

`DIRECT-P2P` is reserved for a reachable endpoint supplied by the E2E NAT-traversal layer. FloatClip does not need broadcast/mDNS to use that path.


## BondProxy / E2E endpoint feed

Set `FLOATCLIP_ENDPOINT_FILE=/run/user/$UID/floatclip/bondproxy.endpoint` in `~/.config/floatclip/linux.env`. The daemon re-reads the file before every reconnect, so NAT traversal can replace the reachable address without restarting FloatClip. Accepted examples:

```text
p2p|10.7.0.8|24582
```

or:

```text
endpoint=10.7.0.8:24582 path=p2p state=reachable
```

The feed supplies routing only. Authentication still requires the already-trusted FloatClip relation token, so a compromised endpoint provider cannot authorize a new peer. Last known valid routing remains usable if the provider file temporarily disappears; malformed or `state=offline` updates are rejected rather than silently trusted.



## Multi-peer registry and hub mode

New installations should use the AES-GCM encrypted trusted-peer registry (maximum 8 peers). The legacy single `peer.key` remains supported and migrates lazily. Tokens are never printed by the CLI.

```sh
# Create a relation and a 0600 token file for private transfer to the other device.
floatclip-linux-cli peer-generate ~/.local/share/floatclip Windows ~/floatclip-windows.token

# Or import a 32-byte token received through an authenticated private channel.
floatclip-linux-cli peer-add ~/.local/share/floatclip Android ~/floatclip-android.token
floatclip-linux-cli peer-list ~/.local/share/floatclip
floatclip-linux-cli peer-set-endpoint ~/.local/share/floatclip <relation> 10.7.0.8:24582 P2P
floatclip-linux-cli probe-peer ~/.local/share/floatclip <relation>
```

`FLOATCLIP_MODE=hub` is the installer default. One Linux `ClipboardSync` core keeps a stable device identity and stable event ID/clock across all recipients while maintaining concurrent authenticated sessions. A local text or PNG copy fans out to the intended peers; a pending image is removed only after each intended relation ACKs it. If one peer is offline, other peers receive immediately and the offline peer is retried later.

Hub mode also listens for already-trusted inbound sessions on `FLOATCLIP_LISTEN_ENDPOINT` (default `0.0.0.0:24582`). Knowing the address is never enough to connect: the existing 32-byte relation token is still required by `TransportCrypto` before a session is attached.

For dynamic NAT traversal with multiple peers, set:

```text
FLOATCLIP_ENDPOINT_DIR=/run/user/1000/floatclip/endpoints
```

The hub reads `<relation>.endpoint` independently for each peer using either `p2p|10.7.0.8|24582` or `endpoint=10.7.0.8:24582 path=p2p state=reachable`. A successfully used address is written back as that peer's last-known endpoint, so a temporary provider outage after restart does not erase the last working path.

A typical `~/.config/floatclip/linux.env` is:

```text
FLOATCLIP_MODE=hub
FLOATCLIP_NAME=OrangePi
FLOATCLIP_LISTEN_ENDPOINT=0.0.0.0:24582
FLOATCLIP_ENDPOINT_DIR=/run/user/1000/floatclip/endpoints
```

## Runtime packaging and desktop session

`linux/build.sh` creates both the small application JAR and a trimmed Java 17 `jlink` runtime (`java.base` + `java.desktop`). `install-user.sh` installs that runtime under `~/.local/lib/floatclip/runtime`, and the launcher prefers it, so the daemon does not depend on a system JDK/JRE or on the development checkout.

The launcher discovers the current user's X11 socket and readable Xauthority when LightDM/systemd did not import `DISPLAY`/`XAUTHORITY`. It never runs `xhost +`. The systemd unit intentionally leaves `PrivateTmp` disabled because the real X11 socket lives at `/tmp/.X11-unix`; the other sandboxing controls (`NoNewPrivileges`, `ProtectSystem`, `ProtectHome`, `RestrictSUIDSGID`, `LockPersonality`) remain enabled.

## Direct pairing over a reachable IP path

For first trust over LAN/Tailscale/BondProxy, Linux can now pair without printing or manually copying the 32-byte relationship token. The pairing protocol uses ephemeral P-256 ECDH, an 8-byte human-compared short authentication string (SAS), and AES-GCM for the generated relationship token. A MITM that terminates separate ECDH sessions produces a different SAS; a pure relay cannot derive the ECDH secret/token.

Pairing uses a separate temporary port (24583 is recommended); normal authenticated sync remains on 24582:

```sh
# Linux connects to a peer whose “Add device” window is open.
floatclip-linux-cli pair-connect ~/.local/share/floatclip Android 10.7.0.8:24583 P2P

# Or Linux opens a 90-second pairing listener.
floatclip-linux-cli pair-listen ~/.local/share/floatclip Windows 0.0.0.0:24583 LAN
```

Both sides must display the same code and both users must confirm it. Persistence is transactional: if either side rejects or cannot save the credential, the other side does not retain a one-sided authorization.
