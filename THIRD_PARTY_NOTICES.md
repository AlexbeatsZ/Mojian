# Third-party notices

## Microsoft Fluent UI System Icons

The Android interface includes a small, source-selected subset of the regular 24 px icons from
[microsoft/fluentui-system-icons](https://github.com/microsoft/fluentui-system-icons). The original
drawing/navigation subset came from artifact version `1.1.315`; Start-ribbon additions came from
repository commit `fb047fb395f4`. Drawing-ribbon insert-space/background formatting, View/split,
and icon-only Insert-ribbon controls adhere to the regular 24 px Fluent vector specification. The icons are used for ordinary product controls;
no Microsoft or OneNote logo, brand art, screenshot, or proprietary OneNote asset is included.

Copyright (c) Microsoft Corporation.

MIT License

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and
associated documentation files (the "Software"), to deal in the Software without restriction,
including without limitation the rights to use, copy, modify, merge, publish, distribute,
sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial
portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT
NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES
OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

## Google Material 3 Expressive preview

The interactive proposal in `docs/previews/mojian-material-expressive.html` embeds the
uncontained loading-indicator demonstration from Material Components for Android 1.14.0:
https://github.com/material-components/material-components-android/blob/1.14.0/docs/components/assets/loadingindicator/loading-indicator.gif

Copyright Google LLC / The Android Open Source Project. Licensed under the Apache License 2.0;
see `shared/material/LICENSE-MATERIAL.txt`. The preview embeds the checked-in Material Symbols
Rounded SVG assets as data-URI masks and uses system text fonts. No runtime font download or
proprietary Google product artwork is included.

The reference GIF is decoded into transparent, theme-colored coverage frames with
`omggif` version 1.0.10, Copyright (c) 2013 Dean McNamee, MIT License.
The embedded decoder retains its full MIT license notice. Source:
https://github.com/deanm/omggif
Pinned distribution: https://cdn.jsdelivr.net/npm/omggif@1.0.10/omggif.js

The revised preview also embeds `@material/material-color-utilities` version 0.3.0
(Google LLC, Apache License 2.0), obtained as a dependency-free bundle from esm.sh.
The embedded bundle retains its original license notices. Source:
https://github.com/material-foundation/material-color-utilities

This utility generates complete tonal palettes from custom/example system seed colors.
It does not read native system colors or user wallpaper from the conversation preview.

## fractional-indexing (rocicorp)

`tools/folder-library/fractional-index.mjs` and the client ports of the same algorithm are derived from
https://github.com/rocicorp/fractional-indexing, released under CC0-1.0 (public domain dedication).

## Native Material theme and motion

Android uses Material Components for Android 1.14.0 (Google LLC, Apache-2.0), including
LoadingIndicator and the bundled material-color-utilities. Native Google Material Symbols
source assets and generated vector resources use the same Apache-2.0 license.

Windows uses Bdziam.DynamicColor 0.0.11, a C# port of Google's Material Color Utilities
(Apache-2.0): https://github.com/pmikstacki/Bdziam.DynamicColor
The Windows loading renderer derives transparent coverage masks from the Google reference
GIF described above and retains its frame timing; it is not an official Google WPF component.
