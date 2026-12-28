"""Display copies of HEIF/AVIF pages, leaving the source bytes untouched."""

from __future__ import annotations

import io

from PIL import Image, ImageOps
from pillow_heif import register_heif_opener

register_heif_opener()


def portable_comic_image(data: bytes) -> bytes:
    """Convert one primary frame at its full dimensions for platform decoders."""
    with Image.open(io.BytesIO(data)) as source:
        image = ImageOps.exif_transpose(source)
        if image.mode not in {"RGB", "RGBA", "L", "LA", "P"}:
            image = image.convert("RGBA" if "A" in image.getbands() else "RGB")
        output = io.BytesIO()
        image.save(output, format="PNG", compress_level=2)
        return output.getvalue()


def needs_portable_image(media_type: str | None) -> bool:
    return media_type in {"image/avif", "image/heic", "image/heif"}
