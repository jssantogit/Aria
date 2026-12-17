# Native audio codec sources

`build.sh` downloads release source archives, verifies their SHA-256 values, and
statically links only the encoders needed by the Android conversion feature.
The release APK includes the resulting `libffmpegJNI.so` for the supported
Android ABIs. Source archives are not committed to this repository.
A local Android build requires the NDK and NASM; x86_64 is built with x86 assembly enabled so every linked symbol is defined.

| Component | Version | Source | License |
| --- | --- | --- | --- |
| librempeg | `8e8b221e207f685119fcfe276ae28c94ff6f5aa0` | https://github.com/librempeg/librempeg | GPL-3.0-or-later build (`--enable-gpl --enable-version3`; no AGPL components enabled) |
| LAME | 3.100 | https://downloads.sourceforge.net/lame/lame-3.100.tar.gz | LGPL-2.0-or-later library; SHA-256 `ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e` |
| libogg | 1.3.6 | https://downloads.xiph.org/releases/ogg/libogg-1.3.6.tar.xz | BSD-3-Clause; SHA-256 `5c8253428e181840cd20d41f3ca16557a9cc04bad4a3d04cce84808677fa1061` |
| libvorbis | 1.3.7 | https://downloads.xiph.org/releases/vorbis/libvorbis-1.3.7.tar.xz | BSD-3-Clause; SHA-256 `b33cc4934322bcbf6efcbacf49e3ca01aadbea4114ec9589d1b1e9d20f72954b` |
| Opus | 1.5.2 | https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz | BSD-3-Clause with the Xiph patent grant; SHA-256 `65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1` |

The main application already distributes librempeg under GPLv3. Preserve the
upstream license texts and source offers with every distributed binary. The
build script pins archive digests so recipients can reproduce the exact
third-party sources used for a build.
