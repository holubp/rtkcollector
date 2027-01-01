"""RC23 diagnostic capture load report comparison interface."""

from pathlib import Path


def compare_report(report_dir: Path, *, expected_sha: str | None = None) -> dict:
    """Return a comparison summary, or raise ValueError for invalid evidence."""
    raise NotImplementedError("Task 17 RED: load gate not implemented")
