"""Livetest compatibility shim for running against Python RNS 1.6.x.

RNS 1.6.x turns proof-of-work stamps on by default:

  RNS/Transport.py:  STAMPS_ENABLED / STAMPS_ENFORCED / LR_STAMPS_ENFORCED /
                     STAMP_DESTINATIONS / STAMP_PRS / STAMP_LRS are all True,
                     DESTINATION_VALUE = 25.0, LR_COST = 12.5

With those defaults a reference peer

  * drops every announce that does not carry a valid stamp
    (RNS/Identity.py validate_announce -> "no_stamp" / "invalid_stamp"),
  * rejects every link request whose X25519 key is not itself a stamped key
    (RNS/Link.py validate_request -> "Insufficient link request stamp value"),
  * spends tens of seconds of CPU mining a stamp for its own announces
    (RNS/Destination.py announce -> Transport.enqueue_stamped_announce).

The Java port does not implement 1.6.x stamps yet, so the livetest steps --
which were written against RNS 1.5.2 -- cannot pass against a stock 1.6.x
reference. This shim turns the stamp machinery off on the *reference* side so
the steps keep measuring the rest of the wire protocol.

Activation:
  * on by default (RNS_STAMP_COMPAT unset or != "0")
  * set RNS_STAMP_COMPAT=0 to keep 1.6.x defaults (required once the Java side
    implements stamps, or to reproduce a stamp-related failure)
"""

import os
import sys

_ENV = "RNS_STAMP_COMPAT"
_DISABLED = (
    "STAMPS_ENABLED",
    "STAMPS_ENFORCED",
    "LR_STAMPS_ENFORCED",
    "STAMP_DESTINATIONS",
    "STAMP_PRS",
    "STAMP_LRS",
    "ALWAYS_STAMP_LRS",
)


def _apply():
    import RNS

    version = getattr(getattr(RNS, "_version", None), "__version__", "")
    try:
        major, minor = (int(part) for part in version.split(".")[:2])
    except (TypeError, ValueError):
        return

    if (major, minor) < (1, 6):
        return

    for name in _DISABLED:
        setattr(RNS.Transport, name, False)

    print(
        f"[compat] RNS {version}: stamp enforcement disabled for this run "
        f"({_ENV}=0 keeps reference defaults). The Java port has no 1.6.x stamps.",
        file=sys.stderr,
    )


if os.environ.get(_ENV, "1") != "0":
    try:
        _apply()
    except Exception as exc:  # never break the reference process
        print(f"[compat] stamp shim not applied: {exc}", file=sys.stderr)
