"""Generate the Huici desktop & system-tray .ico icon using Pillow."""

from __future__ import annotations

from pathlib import Path
from PIL import Image, ImageDraw


def create_huici_icon(output_path: Path) -> Path:
    """Create a crisp supersampled multi-resolution Huici sage-green badge .ico file."""
    output_path = Path(output_path)
    output_path.parent.mkdir(parents=True, exist_ok=True)

    size = 512
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)

    pad = 32
    draw.rounded_rectangle(
        [pad, pad, size - pad, size - pad],
        radius=116,
        fill=(37, 84, 63, 255),
    )
    draw.rounded_rectangle(
        [pad + 20, pad + 20, size - pad - 20, size - pad - 20],
        radius=96,
        outline=(74, 134, 110, 200),
        width=8,
    )

    cream = (247, 250, 247, 255)
    soft_leaf = (212, 232, 220, 255)

    draw.line([(256, 392), (256, 220)], fill=cream, width=28)
    draw.polygon(
        [(256, 272), (352, 172), (388, 220), (336, 304), (256, 304)],
        fill=cream,
    )
    draw.polygon(
        [(256, 308), (164, 224), (136, 264), (184, 332), (256, 332)],
        fill=soft_leaf,
    )
    draw.ellipse([232, 376, 280, 424], fill=cream)

    sizes = [(16, 16), (20, 20), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)]
    img.save(output_path, format="ICO", sizes=sizes)
    return output_path


if __name__ == "__main__":
    target = Path(__file__).with_name("huici.ico")
    create_huici_icon(target)
    print(f"Generated {target}")
