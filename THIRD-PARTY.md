# Third-party code

One component in this repository is not ours:

| where | what | licence |
|---|---|---|
| `core/src/io/nayuki/` | Project Nayuki's [qrcodegen](https://www.nayuki.io/page/qr-code-generator-library) — the QR encoder the camera's LCD uses for the two join codes | MIT, vendored with its original header |

Everything else here is MIT, as in [LICENSE](LICENSE).

The Wi-Fi Direct broadcast names and the auto-power-off intent were learned from
[PMCADemo](https://github.com/ma1co/PMCADemo) (MIT) and from
[Recipe Lab](https://github.com/voxivoid/recipe-lab-sony-pmca)'s documentation. No
code from either is copied: the protocol here is compatible in spirit and written
from scratch. No Sony keys, firmware images or signing material are in this
repository.
