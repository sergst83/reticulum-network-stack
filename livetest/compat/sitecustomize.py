"""Livetest compatibility shim for running against Python RNS 1.6.x.

RNS 1.6.x turns proof-of-work stamps on by default:

  RNS/Transport.py:  STAMPS_ENABLED / STAMPS_ENFORCED / LR_STAMPS_ENFORCED /
                     STAMP_DESTINATIONS / STAMP_PRS / STAMP_LRS are all True,
                     DESTINATION_VALUE = 25.0, LR_COST = 12.5

There are two independent knobs this shim understands:

  RNS_STAMP_COMPAT  (default "1")
      "0" leaves the reference's 1.6.x stamp enforcement exactly as shipped,
      which is what the Java port is verified against. Any other value turns
      the stamp machinery off on the *reference* side so the pre-stamp livetest
      steps can still measure the rest of the wire protocol.

  RNS_STAMP_LEVEL  (default unset)
      A uniform stamp difficulty (cost/value) applied to the reference. Java
      reads the same variable (TransportConstant.stampDifficulty) so both peers
      agree. This keeps enforcement ON while making the reference's single-core
      Python miner fast enough for CI; production runs leave it unset and get
      the exact RNS 1.6.2 defaults (announce 23.5/25.0, PR 15.8, LR 12.5).
"""

import os
import sys

_COMPAT_ENV = "RNS_STAMP_COMPAT"
_LEVEL_ENV = "RNS_STAMP_LEVEL"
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

    # Keep enforcement, but lower the uniform difficulty when requested.
    level = os.environ.get(_LEVEL_ENV, "").strip()
    if level:
        try:
            value = float(level)
        except ValueError:
            value = None
        if value is not None and 0 <= value <= RNS.Transport.STAMP_COST_CAP:
            for name in (
                "DESTINATION_COST",
                "DESTINATION_VALUE",
                "PR_COST",
                "PR_VALUE",
                "LR_COST",
            ):
                setattr(RNS.Transport, name, value)
            print(
                f"[compat] RNS {version}: stamp difficulty lowered to {value} "
                f"({_LEVEL_ENV}) with enforcement left on.",
                file=sys.stderr,
            )

    if os.environ.get(_COMPAT_ENV, "1") != "0":
        for name in _DISABLED:
            setattr(RNS.Transport, name, False)

        print(
            f"[compat] RNS {version}: stamp enforcement disabled for this run "
            f"({_COMPAT_ENV}=0 keeps reference defaults).",
            file=sys.stderr,
        )


if True:
    try:
        _apply()
    except Exception as exc:  # never break the reference process
        print(f"[compat] stamp shim not applied: {exc}", file=sys.stderr)
