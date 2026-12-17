"""Regulus compliance controls for Google ADK Python agents.

The controls run in ``regulus-server`` (the Java core); this package is the ADK plugin that
calls it and fails closed when it cannot.
"""

from . import state
from .client import Decision, RegulusClient, RegulusUnavailableError
from .plugin import RegulusPlugin

__all__ = ["Decision", "RegulusClient", "RegulusPlugin", "RegulusUnavailableError", "state"]
__version__ = "0.1.0.dev0"
