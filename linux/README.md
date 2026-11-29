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
```

`generate-peer-key` is for isolated prototype testing. For a real Android/Windows/Linux relationship the same trusted relation must be established by the future pairing flow; do not transmit `peer.key` over an unauthenticated channel.

The service is enabled for the graphical user session with `Restart=on-failure`; it is not started by the installer because an endpoint and valid peer credential must exist first. X11 clipboard access is abstracted behind `ClipboardBackend`. The current polling backend is text-only and cannot guarantee capture of every intermediate X11 clipboard transition; that limitation is explicit until an event-driven backend is added.

`DIRECT-P2P` is reserved for a reachable endpoint supplied by the E2E NAT-traversal layer. FloatClip does not need broadcast/mDNS to use that path.
