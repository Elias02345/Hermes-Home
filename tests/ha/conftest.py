"""Makes the integration of this repository visible next to the test components of Home Assistant."""

from pathlib import Path

import pytest


@pytest.fixture(autouse=True)
def own_components(hass):
    import custom_components

    here = str(Path(__file__).resolve().parents[2] / "custom_components")
    if here not in custom_components.__path__:
        custom_components.__path__.insert(0, here)
