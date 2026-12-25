# WLAN-Touchpad protocol v1 (port 47800) - implement exactly
Pairing code: 8 characters from ABCDEFGHJKLMNPQRSTUVWXYZ23456789, cryptographically random, displayed XXXX-XXXX. Normalised = upper-case, only alphabet characters kept.
key = PBKDF2-HMAC-SHA256(password = ASCII normalised code, salt = ASCII "WlanTouchpad-v1", 100000 iterations, 32 bytes). Derive once per code and cache.
UDP discovery: datagram with exactly ASCII "WTPD1?" to UDP 47800 is answered to the sender with ASCII "WTPD1!" followed by the UTF-8 machine name.
TCP 47800, TCP_NODELAY:
1. After accept the server sends 16 random bytes serverNonce.
2. Client sends 52 bytes: ASCII "WTP1" + clientNonce(16) + HMAC-SHA256(key, ASCII "client" + serverNonce + clientNonce)(32).
3. Server success: 33 bytes 0x01 + HMAC-SHA256(key, ASCII "server" + serverNonce + clientNonce). The client must verify it. Failure: single byte 0x00, then close. A server may also close immediately after accept (IP temporarily blocked).
4. sessionKey = HMAC-SHA256(key, ASCII "session" + serverNonce + clientNonce).
5. Client sends fixed 13-byte frames: type(1) + a(int16 BE) + b(int16 BE) + first 8 bytes of HMAC-SHA256(sessionKey, counter(uint32 BE) + the 5 bytes before). counter starts at 0, +1 per frame. Wrong MAC or unknown type closes the connection.
Types: 1 relative move a=dx b=dy; 2 button a=1 left/2 right, b=1 down/0 up; 3 scroll a=vertical wheel delta, b=horizontal wheel delta (120 = one notch, smaller allowed, positive a = scroll up, positive b = right); 4 volume a=1 up, 2 down, 3 mute toggle, b=0; 5 ping a=b=0, server answers with single byte 0x05.
Client pings every 2 s; the server drops a client after 6 s without a frame; the client treats 6 s without pong as connection lost.
