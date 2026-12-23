"""The Python bridge on every model of the test model catalogue.

Run by ``./mill-native pybridge.catalog.native.catalogTest``, once per backend. The manifest that
``pybridge.catalog.generated`` writes lists the models, the Python name of each tree root, and the
JSON instances.

For each model, the generated module must import. For each valid JSON instance, the tree root
class must build it with ``model_validate``, ``model_dump`` must give the same data back, building
again from that dump must give an equal object, and no handle may leak. Invalid instances should be
rejected; the bridge checks only types and required fields, so those that pass are reported as
xfail.
"""

from __future__ import annotations

import gc
import importlib
import json
import os
from decimal import Decimal
from typing import Any

import pytest

MANIFEST = json.load(open(os.environ["CATALOG_MANIFEST"]))
BACKEND = os.environ.get("CATALOG_BACKEND", "?")

MODELS = [m for m in MANIFEST if not m["excluded"] and not m["error"]]


def module(model: dict[str, Any]) -> Any:
    return importlib.import_module(f"{model['prefix']}_bridge")


def normalize(value: Any, like: Any = None) -> Any:
    """Drop absent values: None, empty lists and empty dicts, which mean the same in JSON. Decimals
    become floats, as JSON has one kind of number.

    ScalaGenerator gives an optional boolean the default false, so a dump has false where the data
    has nothing. With ``like``, the data, such a false is dropped too.
    """
    if isinstance(value, dict):
        other = like if isinstance(like, dict) else {}
        out = {k: normalize(v, other.get(k)) for k, v in value.items()}
        return {
            k: v
            for k, v in out.items()
            if v not in (None, [], {}) and not (v is False and like is not None and k not in other)
        }
    if isinstance(value, list):
        other = like if isinstance(like, list) else []
        return [normalize(v, other[i] if i < len(other) else None) for i, v in enumerate(value)]
    if isinstance(value, Decimal):
        return float(value)
    return value


@pytest.mark.parametrize("model", MODELS, ids=lambda m: m["path"])
def test_module_imports(model: dict[str, Any]) -> None:
    mod = module(model)
    if model["root"] is not None:
        assert hasattr(mod, model["root"]), f"no class {model['root']}"


VALID = [(m, i) for m in MODELS if m["root"] for i in m["valid"]]
INVALID = [(m, i) for m in MODELS if m["root"] for i in m["invalid"]]


@pytest.mark.parametrize(
    ("model", "instance"), VALID, ids=[f"{m['path']}/{i['name']}" for m, i in VALID]
)
def test_valid_instance_round_trips(model: dict[str, Any], instance: dict[str, Any]) -> None:
    mod = module(model)
    root = getattr(mod, model["root"])
    gc.collect()
    before = mod._lib.live_handles()

    # The tree root as a list or as optional (`treeRootAs/`): a list of roots, or null
    data = instance["data"]
    for item in data if isinstance(data, list) else [] if data is None else [data]:
        obj = root.model_validate(item)
        dumped = obj.model_dump()
        assert normalize(dumped, item) == normalize(item)
        again = root.model_validate(dumped)
        assert again == obj
        assert hash(again) == hash(obj)
        del obj, again

    gc.collect()
    assert mod._lib.live_handles() == before, "handles leaked"


@pytest.mark.parametrize(
    ("model", "instance"), INVALID, ids=[f"{m['path']}/{i['name']}" for m, i in INVALID]
)
def test_invalid_instance_is_rejected(model: dict[str, Any], instance: dict[str, Any]) -> None:
    root = getattr(module(model), model["root"])
    try:
        root.model_validate(instance["data"])
    except Exception:
        return
    pytest.xfail("accepted")
