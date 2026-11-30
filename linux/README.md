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
