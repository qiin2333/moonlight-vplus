# LAN-paired strict direct connection (draft)

This is an opt-in prototype. Ordinary builds retain their existing EasyTier
library and do not start LAN enrollment or the strict connection path.

To build a test APK, provide both `-PstrictEasyTierJniDir=<directory>` and
`-PstrictEasyTierSha256=<lowercase SHA-256>`. The directory is a complete
`jniLibs` tree. It must contain the strict arm64 JNI and unchanged copies of
the other libraries from `app/src/main/jniLibs`; configuration fails if the
strict digest or other library contents do not match. The JNI is kept unstripped
so the packaged bytes can be checked against that digest. The application also
checks the installed JNI hash and strict ABI before starting a connection.

No strict JNI or reproducible source build is supplied by this change. The
experimental core and its source provenance, cryptographic protocol, binary
reproducibility and distribution need independent review before a release can
enable this feature. A matching, trusted strict Sunshine build and an available
discovery service are also required.

Enrollment is offered only after successful GameStream pairing on a verified
physical LAN. It reuses the paired TLS identities and keeps the per-host key
wrapped in Android Keystore. Subsequent data must use the selected strict
direct peer and the paired Sunshine certificate; failed checks close the
connection rather than selecting a relay. A public discovery service can carry
control traffic even when application traffic is direct.

An earlier prototype was tested with one OPPO phone over mobile data, including
actual audio and video. This draft rebases that work onto the current mainline;
its own release build, clean-build reproducibility, wider device/network matrix,
revocation/removal lifecycle, timeout cancellation and long-running reconnects
remain to be verified. A successful direct attempt cannot guarantee that every
pair of NATs can establish a direct path.
