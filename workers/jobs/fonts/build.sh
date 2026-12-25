#!/bin/sh
# Makes the two fonts of the CV from Noto Sans (Latin, Greek, Cyrillic), Noto Sans Armenian and a few signs of Noto Sans
# Math (arrows, "at least"): one file per weight that has all of these and nothing else. Run it only to change what the fonts cover; the results are committed.
# Needs npm (it fetches the original files) and Python with fonttools: pip install fonttools
set -eu
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
for name in noto-sans noto-sans-armenian noto-sans-math; do
	file=$(npm pack --silent "@expo-google-fonts/$name@0.4.2")
	mkdir "$name" && tar xzf "$file" -C "$name" --strip-components 1
done
# Without ligatures, so that text copied out of a CV has the letters that were typed.
latin="U+0020-052F,U+1C80-1C88,U+1D00-1FFF,U+2000-206F,U+2070-209F,U+20A0-20CF,U+2100-218F,U+2212,U+25CC,U+2C60-2C7F,U+2DE0-2DFF,U+A640-A69F,U+A720-A7FF,U+FE20-FE2F,U+FFFD"
for weight in 400Regular 600SemiBold; do
	pyftsubset "noto-sans/$weight/NotoSans_$weight.ttf" --unicodes="$latin" --layout-features=ccmp,locl,kern,mark,mkmk --no-hinting --output-file=latin.ttf
	pyftsubset "noto-sans-armenian/$weight/NotoSansArmenian_$weight.ttf" --unicodes="U+0530-058F" --layout-features=kern,mark --no-hinting --output-file=armenian.ttf
	pyftsubset noto-sans-math/400Regular/NotoSansMath_400Regular.ttf --unicodes="U+2190-2199,U+2248,U+2260,U+2264,U+2265" --layout-features= --no-hinting --output-file=signs.ttf
	pyftmerge latin.ttf armenian.ttf signs.ttf --drop-tables=STAT --output-file="$here/NotoSans-${weight#[0-9][0-9][0-9]}.ttf"
done
{
	head -n 1 noto-sans-armenian/LICENSE_FONT
	head -n 1 noto-sans-math/LICENSE_FONT
	cat noto-sans/LICENSE_FONT
} > "$here/OFL.txt"
