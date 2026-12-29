"""Livetest compatibility shim for running against Python RNS 1.6.x.

RNS 1.6.x turns proof-of-work stamps on by default:

  RNS/Transport.py:  STAMPS_ENABLED / STAMPS_ENFORCED / LR_STAMPS_ENFORCED /
                     STAMP_DESTINATIONS / STAMP_PRS / STAMP_LRS are all True,
                     DESTINATION_VALUE = 25.0, LR_COST = 12.5

By default this shim changes nothing: a bare ``livetest/stepN/run.sh`` checks
the Java port against the reference exactly as shipped. There are two knobs:

  RNS_STAMP_COMPAT  (default "0")
      Anything other than "0" disables the stamp machinery on the reference so
      the pre-1.6 wire behaviour can still be exercised. Java honours the same
      variable (TransportConstant.STAMP_COMPAT), so both peers stay in sync.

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

# The reference cancels link- and path-request stamp generation after 15s
# (Transport.LINK_STAMP_TIMEOUT / PR_STAMP_TIMEOUT). Mining a link request
# means generating an X25519 key pair per candidate; without the ``cryptography``
# backend RNS falls back to its pure-Python X25519 (~1.4ms per candidate), so at
# the stock cost of 12.5 the expected 5.8k candidates need ~7s and a normal tail
# crosses 15s. The generation job is then cancelled and the link fails, even
# though the stamp would have been perfectly valid. These are local watchdogs,
# not protocol rules, so give the reference's own miner room to finish at stock
# difficulty. (The Java miner is orders of magnitude faster and needs no
# adjustment.)
_STOCK_WATCHDOG_S = 120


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

    if os.environ.get(_COMPAT_ENV, "0") != "0":
        for name in _DISABLED:
            setattr(RNS.Transport, name, False)

        print(
            f"[compat] RNS {version}: stamp enforcement disabled for this run "
            f"({_COMPAT_ENV} is not 0).",
            file=sys.stderr,
        )
    else:
        # Stamps stay enabled, so the reference itself will mine them.
        for name in ("LINK_STAMP_TIMEOUT", "PR_STAMP_TIMEOUT"):
            if getattr(RNS.Transport, name, 0) < _STOCK_WATCHDOG_S:
                setattr(RNS.Transport, name, _STOCK_WATCHDOG_S)


if True:
    try:
        _apply()
    except Exception as exc:  # never break the reference process
        print(f"[compat] stamp shim not applied: {exc}", file=sys.stderr)
