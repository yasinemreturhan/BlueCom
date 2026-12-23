# Third-party sources

## opus

- Upstream: https://opus-codec.org, release **1.5.2**
- Source: `opus-1.5.2.tar.gz` from the GitHub release and downloads.xiph.org (identical);
  SHA-256 `65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1`
- License: BSD-3-Clause (see `opus/COPYING`)
- Local change: removed the neural-network weight files (`dnn/*_data.c`, `dnn/torch`) to keep the
  repository small. They are only compiled with `OPUS_DRED`, `OPUS_DEEP_PLC` or `OPUS_OSCE`, which
  BlueCom does not enable.

## rnnoise

- Upstream: https://github.com/xiph/rnnoise, release **0.2** (`rnnoise-0.2.tar.gz` from the GitHub release)
- SHA-256 `90fce4b00b9ff24c08dbfe31b82ffd43bae383d85c5535676d28b0a2b11c0d37`
- License: BSD-3-Clause (see `rnnoise/COPYING`)
- Vendored: `src/`, `include/`, license files. Removed the training/tool programs
  (`dump_features.c`, `write_weights.c`); `rnnoise_data.c` holds the built-in model weights.
- Local addition: `src/os_support.h` (two macros). The 0.2 tarball includes it from the NEON
  code path but does not ship it, so ARM builds fail without it.
