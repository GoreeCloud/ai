"""Validated dense embedding codec boundary, not a vector database."""
import math
from engines.pgvector_python.pgvector import Vector

def encode_embedding(values: list[float]) -> bytes:
    if not isinstance(values, list) or not 1 <= len(values) <= 16000:
        raise ValueError("Expected a nonempty bounded dense embedding")
    if any(type(x) not in (int, float) for x in values):
        raise ValueError("Embedding elements must be finite float32 values")
    try:
        if not all(math.isfinite(x) for x in values):
            raise ValueError
        vec = Vector(values)
        if not all(math.isfinite(x) for x in vec.to_list()):
            raise ValueError
    except (ValueError, OverflowError, TypeError):
        raise ValueError("Embedding elements must be finite float32 values") from None
    return vec.to_binary()
