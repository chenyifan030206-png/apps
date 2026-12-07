"""Generate small, reproducible raster fixtures using Pillow, pillow-heif and pillow-jxl-plugin."""
import argparse
from pathlib import Path
import struct
from PIL import Image, ImageCms, ImageDraw
from pillow_heif import register_heif_opener
import pillow_jxl  # Registers the Pillow JPEG XL codec.

register_heif_opener()


def write_psd(path, image):
    # PSD's raw flattened composite, with one plane per channel.
    header = struct.pack(">4sH6xHIIHH", b"8BPS", 1, 3, image.height, image.width, 8, 3)
    path.write_bytes(header + bytes(14) + b"".join(channel.tobytes() for channel in image.split()))


def main(path):
    path.mkdir(parents=True, exist_ok=True)
    image = Image.new("RGB", (1600, 1000), (48, 89, 120))
    draw = ImageDraw.Draw(image)
    draw.rectangle((100, 200, 1480, 795), fill=(110, 140, 160))
    draw.rectangle((25, 25, 95, 95), fill=(255, 255, 255))
    draw.rectangle((1100, 80, 1560, 900), fill=(165, 70, 40))
    image.save(path / "photo.jpg", quality=97, progressive=True)
    image.save(path / "photo.webp", lossless=True)
    image.save(path / "photo.jp2", format="JPEG2000")
    image.save(path / "photo.j2k", format="JPEG2000", no_jp2=True)
    image.save(path / "sprite.ico", sizes=[(64, 64)])
    image.save(path / "photo.heic", quality=85)
    image.save(path / "photo.avif", quality=88)
    image.save(path / "photo.bmp")
    image.save(path / "photo.gif", save_all=True,
               append_images=[Image.new("RGB", image.size, (50, 240, 4))], duration=500)
    image.save(path / "photo.tga", compression="tga_rle")
    image.save(path / "photo.ppm")
    write_psd(path / "photo.psd", image)
    image.convert("L").save(path / "photo.pgm")
    image.save(path / "jpeg-compressed.tiff", compression="jpeg")
    # One small nonflat HDR image, stored as valid Radiance RGBE scanlines.
    path.joinpath("photo.hdr").write_bytes(b"#?RADIANCE\nFORMAT=32-bit_rle_rgbe\n\n-Y 48 +X 64\n" +
                                          bytes((140, 150, 166, 129, 90, 120, 140, 128)) * (64 * 48 // 2))
    rgba = image.convert("RGBA")
    alpha = Image.new("L", image.size, 255)
    ImageDraw.Draw(alpha).rectangle((10, 10, 70, 70), fill=0)
    ImageDraw.Draw(alpha).rectangle((90, 10, 140, 70), fill=128)
    rgba.putalpha(alpha)
    rgba.save(path / "alpha.png")
    rgba.save(path / "alpha.jxl", lossless=True)
    srgb = ImageCms.ImageCmsProfile(ImageCms.createProfile("sRGB")).tobytes()
    gray = Image.new("I;16", (512, 160))
    gray.frombytes(struct.pack("<81920H", *(14001 + x * 71 for y in range(160) for x in range(512))))
    orientation = Image.Exif()
    orientation[274] = 6
    gray.save(path / "gray16.tiff", compression="tiff_lzw", exif=orientation)
    image.save(path / "orientation.jpg", exif=orientation, icc_profile=srgb, quality=92)
    path.joinpath("invalid.raw").write_bytes(b"invalid photo")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path)
    main(parser.parse_args().destination)
