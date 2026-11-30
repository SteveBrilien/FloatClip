# Issue: preserve original clipboard source and prevent cross-device sync loops

## Problem

In a multi-device topology (Orange Pi -> Windows -> Android), a received clipboard item can be applied to the local OS clipboard and observed again as a new local copy. The next hop can then show the intermediate device as the source instead of the original source. Multiple direct paths can also deliver the same logical event more than once.

## Required behavior

- Immutable `origin_device_id`, `origin_timestamp` and globally unique `message_id`.
- Separate `last_hop_device_id` from original source.
- Applying a received event to the OS clipboard must not create a new outgoing event.
- Relaying must preserve message identity and original source.
- Deduplicate by message ID across peers/transports with a bounded durable replay window.
- Never deduplicate solely by content hash: two deliberate copies of identical content remain two events.
- Correlate programmatic OS clipboard writes with watcher callbacks on Android, Windows and Linux.
- Keep per-peer ACK/outbox state so rapid copies and offline fan-out are not lost.

Suggested envelope: `message_id`, `origin_device_id`, `origin_timestamp`, `origin_sequence` (or epoch + sequence), `last_hop_device_id`, `hop_count`, `content_hash`, `source_type`.

## Acceptance

1. Orange Pi copies; Windows and Android receive one item whose source remains Orange Pi.
2. Orange Pi -> Windows -> Android forwarding preserves event ID and origin.
3. Same event arriving over two routes is applied once.
4. Two deliberate copies of identical text remain two events.
5. Programmatic clipboard application does not echo as a new local copy.
6. Rapid copies retain order; reconnect and transport switching do not duplicate already-applied items.

GitHub: issue #5.
