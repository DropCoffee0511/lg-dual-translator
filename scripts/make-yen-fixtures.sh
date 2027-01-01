#!/usr/bin/env bash
# ¥/4 이진 글자 픽스처를 만든다. 결과는 텍스트 그림(#=글자, .=배경)이다.
# 임계값을 맞추는 글꼴(tune)과 확인용 글꼴(holdout)을 나눠 둔다.
# 파일명 형식: <split>__<family>__<style>__<height>__<yen|digit>[_blur].txt
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="app/src/test/resources/yen_glyphs"
mkdir -p "$OUT/prices" "$OUT/png" "$OUT/qi"
rm -f "$OUT"/*.txt "$OUT/prices"/*.txt "$OUT/png"/*.txt "$OUT/qi"/*.txt

# family|split|regular|bold
FONTS=(
  "notosanscjk|tune|/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc|/usr/share/fonts/noto-cjk/NotoSansCJK-Bold.ttc"
  "liberationsans|tune|/usr/share/fonts/liberation/LiberationSans-Regular.ttf|/usr/share/fonts/liberation/LiberationSans-Bold.ttf"
  "notosans|tune|/usr/share/fonts/noto/NotoSans-Regular.ttf|/usr/share/fonts/noto/NotoSans-Bold.ttf"
  "opensans|holdout|/usr/share/fonts/TTF/OpenSans-Regular.ttf|/usr/share/fonts/TTF/OpenSans-Bold.ttf"
  "liberationserif|holdout|/usr/share/fonts/liberation/LiberationSerif-Regular.ttf|/usr/share/fonts/liberation/LiberationSerif-Bold.ttf"
  "liberationmono|holdout|/usr/share/fonts/liberation/LiberationMono-Regular.ttf|/usr/share/fonts/liberation/LiberationMono-Bold.ttf"
  "jetbrainsmono|holdout|/usr/share/fonts/TTF/JetBrainsMonoNerdFont-Regular.ttf|/usr/share/fonts/TTF/JetBrainsMonoNerdFont-Bold.ttf"
)

render() {
  # font char height blur(0|1) outfile
  local font="$1" char="$2" height="$3" blur="$4" outfile="$5"
  local args=(-background white -fill black -font "$font" -pointsize 80 "label:$char" -trim -resize "x${height}")
  if [ "$blur" = "1" ]; then
    args+=(-blur 0x0.8)
  fi
  args+=(-threshold 50% -depth 8 "txt:-")
  magick "${args[@]}" | txt_binarize > "$outfile"
}

txt_binarize() {
  awk '
    NR == 1 { split($5, d, ","); w = d[1]; next }
    {
      split($0, p, ":"); split(p[1], c, ",")
      printf($0 ~ /#000000/ ? "#" : ".")
      if (c[1] == w - 1) print ""
    }'
}

# PNG 조각을 표의 OCR 박스 좌표로 잘라 이진 그림으로 바꾼다.
png_crop() {
  # png left top right bottom outfile
  local png="$1" left="$2" top="$3" right="$4" bottom="$5" outfile="$6"
  local w=$((right - left)) h=$((bottom - top))
  magick "$png" -crop "${w}x${h}+${left}+${top}" +repage -colorspace Gray -threshold 70% -depth 8 "txt:-" \
    | txt_binarize > "$outfile"
}

for entry in "${FONTS[@]}"; do
  IFS='|' read -r family split regular bold <<<"$entry"
  for style in regular bold; do
    if [ "$style" = "regular" ]; then font="$regular"; else font="$bold"; fi
    if [ ! -f "$font" ]; then echo "글꼴 없음: $font" >&2; exit 1; fi
    for height in 16 24 40; do
      render "$font" "¥" "$height" 0 "$OUT/${split}__${family}__${style}__${height}__yen.txt"
      render "$font" "4" "$height" 0 "$OUT/${split}__${family}__${style}__${height}__digit.txt"
      if [ "$height" != "40" ]; then
        render "$font" "¥" "$height" 1 "$OUT/${split}__${family}__${style}__${height}__yen_blur.txt"
        render "$font" "4" "$height" 1 "$OUT/${split}__${family}__${style}__${height}__digit_blur.txt"
      fi
      # 전체 가격 문자열: ¥를 4로 읽은 경우와 기호만 빠진 경우 모두 금액이 줄지 않아야 한다.
      for price in "¥4299" "¥4459" "¥44" "¥400" "4299" "4459" "¥299起" "¥39.9起"; do
        slug="${price//¥/yen}"
        slug="${slug//./_}"
        slug="${slug//起/qi}"
        render "$font" "$price" "$height" 0 "$OUT/prices/${family}__${style}__${height}__${slug}.txt"
      done
      # ¥4가 붙고 起가 있는 가격(행렬에는 넣지 않는다)
      for price in "¥4519起" "¥4129起"; do
        slug="${price//¥/yen}"
        slug="${slug//./_}"
        slug="${slug//起/qi}"
        render "$font" "$price" "$height" 0 "$OUT/qi/${family}__${style}__${height}__${slug}.txt"
      done
    done
  done
done
ASSETS="app/src/androidTest/assets"
png_crop "$ASSETS/yen459.png" 116 31 263 88 "$OUT/png/yen459.txt"
png_crop "$ASSETS/yen299.png" 65 33 213 88 "$OUT/png/yen299.txt"
png_crop "$ASSETS/yen39_9.png" 66 26 228 85 "$OUT/png/yen39_9.txt"

echo "픽스처 수: $(ls "$OUT"/*.txt | wc -l) (가격 문자열 $(ls "$OUT/prices"/*.txt | wc -l), PNG $(ls "$OUT/png"/*.txt | wc -l))"
