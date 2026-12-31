"""Local goals, projects and personal time tracker."""

from .storage import GoalsStore, parse_datetime, utc_now

__all__ = ["GoalsStore", "parse_datetime", "utc_now"]
__version__ = "1.0.0"
