#!/bin/sh
set -eu
cd "$(dirname "$0")"

# Embed the sheet because GitHub renders each SVG as a standalone image.
viewport() {
  printf '<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="%s" height="%s" viewBox="%s %s %s %s">\n' "$4" "$5" "$2" "$3" "$4" "$5"
  printf '<title>%s</title>\n<image width="1536" height="1024" xlink:href="data:image/png;base64,' "$1"
  base64 < brand.png | tr -d '\r\n'
  printf '"/>\n</svg>\n'
}
viewport 'tinywindow — Small state. Fast decisions.' 790 464 708 236 > banner.svg
viewport 'tinywindow' 914 96 352 352 > icon.svg
