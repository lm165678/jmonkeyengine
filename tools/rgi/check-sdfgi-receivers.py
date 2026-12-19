"""Check fixed-camera SDFGI PNGs from three independent scenes. See docs/SDFGI.md."""

import argparse
from math import ceil
from pathlib import Path

from PIL import Image, ImageStat


def means(path, size, *regions):
    with Image.open(path) as image:
        if image.size != size or image.mode not in ("RGB", "RGBA"):
            raise ValueError(f"{path} must be an RGB or RGBA capture of size {size}")
        return [ImageStat.Stat(image.crop(box)).mean[:3] for box in regions]


def check(args):
    # Compare a band to its local background so a global gain cannot pass it.
    size = (1212, 580)
    wall, foot = means(args.box / "p2-lit.png", size,
                       (520, 224, 534, 246), (520, 281, 534, 289))
    side, base = means(args.box / "p3-lit.png", size,
                       (503, 442, 525, 461), (503, 517, 525, 526))
    seam, green = means(args.dense / "p4-lit.png", size,
                        (543, 165, 550, 195), (566, 165, 573, 195))
    far, band, near = means(args.dense / "p5-lit.png", size,
                            (708, 285, 732, 299), (708, 336, 732, 354), (708, 390, 732, 404))
    yield "Wall illuminated", wall[1] >= 32
    yield "Wall foot blue excess", foot[2] <= wall[2] + 10
    yield "Box base blue excess", base[2] <= side[2] + 10
    yield "Second vertical seam", green[1] >= 32 and seam[1] >= 0.75 * green[1]
    yield "Floor stripe", min(near[1], far[1]) >= 32 and band[1] >= 0.6 * min(near[1], far[1])

    # A narrow dark line can pass the rectangle mean. Follow the floor
    # towards the camera, staying inside the direct-light shadow.
    with Image.open(args.dense / "p5-lit.png") as image:
        channel = image.getchannel("G")
        rows = [ImageStat.Stat(channel.crop((704, y, 740, y + 1))).mean[0]
                for y in range(310, 379)]
        dip = rows[0] - min(rows)
        step = max(abs(a - b) for a, b in zip(rows, rows[5:]))
        yield f"Floor dip ({dip:.2f} levels)", dip <= 0.1 * rows[0]
        yield f"Floor transition ({step:.2f} levels over 5 rows)", step <= 10

        # Project the wall/floor line in this view. Compare four pixels
        # on each side, then look for a second trough further up the wall.
        # A correction confined to a single voxel can move the seam there.
        ratios = []
        troughs = []
        for y in range(308, 351):
            x = ceil(608.62 + 0.54404 * y)
            profile = [channel.getpixel((i, y)) for i in range(x - 4, x + 15)]
            floor = sum(profile[:4]) / 4
            strips = [sum(profile[i:i + 4]) / 4 for i in range(4, 16)]
            ratios.append(strips[0] / max(floor, 1))
            troughs.append(strips[0] - min(strips))
        yield f"Wall to floor ratio ({min(ratios):.2f})", min(ratios) >= 0.6
        yield f"Offset wall dip ({max(troughs):.2f} levels)", max(troughs) <= 6

        # Follow the sloping front edge. Average clear of the silhouette
        # and compare to a local ramp so a smooth gradient is allowed.
        foot = []
        for x in range(365, 595):
            y = round(466 + (x - 341) * 0.156)
            foot.append(ImageStat.Stat(channel.crop((x, y + 5, x + 1, y + 19))).mean[0])
        strip = [sum(foot[i:i + 8]) / 8 for i in range(len(foot) - 7)]
        deviation = max(abs(b - (a + c) / 2) for a, b, c in zip(strip, strip[13:], strip[26:]))
        yield f"Box foot deviation ({deviation:.2f} levels)", deviation <= 5.5

    # Compare the two sides independently. Also guard the dim floor beside
    # the basin, where a lost aperture is invisible in the whole-frame mean.
    comparisons = [
        ("Courtyard", args.sky, (1056, 454),
         [(122, 98, 187, 138), (861, 132, 926, 172), (275, 298, 296, 322)]),
        ("Arcade", args.arcade, (1060, 442),
         [(365, 238, 475, 276), (640, 120, 658, 180), (612, 349, 647, 371),
          (347, 390, 365, 410)]),
        ("Pillar", args.flight, (1616, 696), [(803, 397, 827, 418), (803, 433, 827, 454)]),
    ]
    if args.hall:
        comparisons.append(("Hall", args.hall, (1060, 442),
                            [(451, 427, 462, 436), (467, 5, 478, 14)]))
    for name, pair, size, regions in comparisons:
        before, after = [means(path, size, *regions) for path in pair]
        for box, reference, sample in zip(regions, before, after):
            yield f"{name} {box}", all(abs(a - b) <= 2 + 0.05 * a
                                       for a, b in zip(reference, sample))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--box", type=Path, required=True, help="spacing 2 captures")
    parser.add_argument("--dense", type=Path, required=True, help="spacing 1 captures")
    for option in ("--sky", "--arcade", "--flight"):
        parser.add_argument(option, type=Path, required=True, nargs=2,
                            metavar=("REFERENCE", "CANDIDATE"))
    parser.add_argument("--hall", type=Path, nargs=2, metavar=("REFERENCE", "CANDIDATE"),
                        help="also check the upper gallery with scene post-processing")
    results = list(check(parser.parse_args()))
    for label, passed in results:
        print("PASS" if passed else "FAIL", label)
    return int(not all(passed for _, passed in results))


if __name__ == "__main__":
    raise SystemExit(main())
