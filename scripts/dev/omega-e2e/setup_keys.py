"""OM-36 local end-to-end, step 1. Runs as root in a helper container with the run's volumes mounted.

Generates ephemeral Ed25519 key pairs and sets owners and modes for the three principals:
  AuraTrade app  uid 10020, gid 10010 (also the consumer group that reads released outputs)
  research runner uid 10001
  release adapter uid 10003, gid 10010
Nothing is written to the host filesystem.
"""

import os

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

AURA = (10020, 10010)
RUNNER = (10001, 10001)
RELEASE = (10003, 10010)


def write(path, data, owner, mode):
    with open(path, "wb") as handle:
        handle.write(data)
    os.chown(path, *owner)
    os.chmod(path, mode)


def pem_private(key):
    return key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                             serialization.NoEncryption())


def pem_public(key):
    return key.public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo)


integration = Ed25519PrivateKey.generate()
release = Ed25519PrivateKey.generate()

write("/keys/integration.pem", pem_private(integration), AURA, 0o600)
write("/keys/release.pub", pem_public(release.public_key()), AURA, 0o644)
write("/trust/integration.pub", pem_public(integration.public_key()), RUNNER, 0o644)
write("/relkey/release.pem", pem_private(release), RELEASE, 0o600)

for path, owner, mode in [("/inbox", AURA, 0o755), ("/raw", RUNNER, 0o755), ("/claims", RUNNER, 0o700),
                          ("/release-out", RELEASE, 0o750), ("/staging", RELEASE, 0o750)]:
    os.chown(path, *owner)
    os.chmod(path, mode)
print("keys and directories prepared")
