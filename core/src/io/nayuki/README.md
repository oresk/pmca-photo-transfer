# Vendored: Project Nayuki's QR Code generator (Java)

Source: https://github.com/nayuki/QR-Code-generator (MIT — see the header in
each file), the `java/src/main/java/io/nayuki/qrcodegen/` package, unmodified
except for one compatibility patch:

* `java.util.Objects.requireNonNull` → a local `nnull(...)` helper, because
  `java.util.Objects` is API 19 and the α6000 runs **Android 2.3.7 (API 10)**;
  calling it there throws `NoClassDefFoundError`.
* `java.nio.charset.StandardCharsets.UTF_8` → `Charset.forName("UTF-8")`, for the
  same reason (also API 19).

Nothing else was touched. Behaviour is identical: `tools/check.sh` and
`tools/run-host.sh --qr` decode the generated code back to its payload with an
independent decoder (OpenCV) as a regression test.

If you ever upgrade the library, re-apply those two substitutions and keep the
check passing.
