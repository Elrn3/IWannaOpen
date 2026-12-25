# Licences

IWannaOpen is free software: you can use, change and redistribute it under the terms of the GNU General Public License,
version 2 only (`LICENSE`). There is no warranty. This file names the work of others that's in it. The app shows it too
("⋮" → "About this app" → "Licences"), followed by the licences of every Rust crate it uses, which
`android/third-party.ps1` collects for each build.

## What it's based on

- OpenGMK, by the OpenGMK Project Developers: GPL-2.0-only. https://github.com/OpenGMK/OpenGMK
- ramen, its window library, by viri: Zlib licence. https://github.com/viriuwu/ramen (now https://github.com/0x08088405/ramen)
- udon, its audio library, by Adam and viri. https://github.com/Adamcake/udon. Its Cargo.toml says GPL-2.0-only and its
  LICENSE file has the Apache License 2.0. Both are by the authors, who use it in OpenGMK; here it's used under the GPL.

All three were changed for IWannaOpen. Their histories say what was changed, by whom and when.

## What comes with the compilers

- The Rust standard library (MIT or Apache-2.0): Copyright (c) The Rust Project Developers. In it are hashbrown
  (Copyright (c) 2016 Amanieu d'Antras), memchr (Copyright (c) 2015 Andrew Gallant), cfg-if, dlmalloc and rustc-demangle
  (Copyright (c) 2014 Alex Crichton), gimli and addr2line (Copyright (c) 2015 The Rust Project Developers), channels by
  the Crossbeam Project Developers (Copyright (c) 2019) and tables made from Unicode's data.
- libc++, libc++abi, libunwind and compiler-rt from the Android NDK, by the LLVM Project: Apache License 2.0 with LLVM
  exceptions.

The MIT licence, for the Rust standard library:

```
Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

The Unicode licence:

```
UNICODE LICENSE V3

COPYRIGHT AND PERMISSION NOTICE

Copyright © 1991-2024 Unicode, Inc.

NOTICE TO USER: Carefully read the following legal agreement. BY
DOWNLOADING, INSTALLING, COPYING OR OTHERWISE USING DATA FILES, AND/OR
SOFTWARE, YOU UNEQUIVOCALLY ACCEPT, AND AGREE TO BE BOUND BY, ALL OF THE
TERMS AND CONDITIONS OF THIS AGREEMENT. IF YOU DO NOT AGREE, DO NOT
DOWNLOAD, INSTALL, COPY, DISTRIBUTE OR USE THE DATA FILES OR SOFTWARE.

Permission is hereby granted, free of charge, to any person obtaining a
copy of data files and any associated documentation (the "Data Files") or
software and any associated documentation (the "Software") to deal in the
Data Files or Software without restriction, including without limitation
the rights to use, copy, modify, merge, publish, distribute, and/or sell
copies of the Data Files or Software, and to permit persons to whom the
Data Files or Software are furnished to do so, provided that either (a)
this copyright and permission notice appear with all copies of the Data
Files or Software, or (b) this copyright and permission notice appear in
associated Documentation.

THE DATA FILES AND SOFTWARE ARE PROVIDED "AS IS", WITHOUT WARRANTY OF ANY
KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT OF
THIRD PARTY RIGHTS.

IN NO EVENT SHALL THE COPYRIGHT HOLDER OR HOLDERS INCLUDED IN THIS NOTICE
BE LIABLE FOR ANY CLAIM, OR ANY SPECIAL INDIRECT OR CONSEQUENTIAL DAMAGES,
OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS,
WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION,
ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THE DATA
FILES OR SOFTWARE.

Except as contained in this notice, the name of a copyright holder shall
not be used in advertising or otherwise to promote the sale, use or other
dealings in these Data Files or Software without prior written
authorization of the copyright holder.
```

The LLVM exceptions:

```
As an exception, if, as a result of your compiling your source code, portions
of this Software are embedded into an Object form of such source code, you
may redistribute such embedded portions in such Object form without complying
with the conditions of Sections 4(a), 4(b) and 4(d) of the License.

In addition, if you combine or link compiled forms of this Software with
software that is licensed under the GPLv2 ("Combined Software") and if a
court of competent jurisdiction determines that the patent provision (Section
3), the indemnity provision (Section 9) or other Section of the License
conflicts with the conditions of the GPLv2, you may retroactively and
prospectively choose to deem waived or otherwise exclude such Section(s) of
the License, but only in their entirety and only with respect to the Combined
Software.
```

## Code that was adapted

What the next sections name was translated to Rust and changed, so it isn't the original. Each file says at its top what
it is based on.

## GameMaker 8.2's core extension (gm82core)

Used in `OpenGMK/gm8emulator/src/gm82/core.rs`. From https://github.com/GM82Project/gm82core, whose LICENSE.txt says:

```

The 8.2 Project

    (c) 2019-2025 renex

    This software is provided 'as-is', without any express or implied
    warranty.  In no event will the authors be held liable for any damages
    arising from the use of this software.

    Permission is granted to anyone to use this software for any purpose,
    including commercial applications, and to alter it and redistribute it
    freely, subject to the following restrictions:

    1. The origin of this software must not be misrepresented; you must not
       claim that you wrote the original software. If you use this software
       in a product, an acknowledgment in the product documentation would be
       appreciated but is not required.

    2. Altered source versions must be plainly marked as such, and must not be
       misrepresented as being the original software.

    3. This notice may not be removed or altered from any source distribution.


    renex
    ultimate.omicron@gmail.com

--------------------------------------------------------------------------------

High Resolution Timer 2

    Copyright (c) 2006 Kyle Smith

    Permission is hereby granted, free of charge, to any person obtaining a copy
    of this software and associated documentation files (the "Software"), to
    deal in the Software without restriction, including without limitation the
    rights to use, copy, modify, merge, publish, distribute, sublicense, and/or
    sell copies of the Software, and to permit persons to whom the Software is
    furnished to do so, subject to the following conditions:

    The above copyright notice and this permission notice shall be included in
    all copies or substantial portions of the Software.

--------------------------------------------------------------------------------

GMLscripts.com License

    Copyright (c) 2007-2025, GMLscripts.com

    This software is provided 'as-is', without any express or implied
    warranty. In no event will the authors be held liable for any damages
    arising from the use of this software.

    Permission is granted to anyone to use this software for any purpose,
    including commercial applications, and to alter it and redistribute it
    freely, subject to the following restrictions:

      1. The origin of this software must not be misrepresented; you must not
         claim that you wrote the original software. If you use this software
         in a product, an acknowledgment in the product documentation would be
         appreciated but is not required.

      2. Altered source versions must be plainly marked as such, and must not be
         misrepresented as being the original software.

      3. This notice may not be removed or altered from any source distribution.

    GMLscripts.com/license

--------------------------------------------------------------------------------

```

Its noise is Ken Perlin's "Improved Noise" (reference implementation: copyright 2002 Ken Perlin), and `power_next`,
`string_hex` and `real_hex` are by Lovey01.

## GameMaker 8.2's Direct3D extensions (gm82dx8 and gm82dx9)

Used in `OpenGMK/gm8emulator/src/gm82/dx.rs`. From https://github.com/GM82Project/gm82dx9 (gm82dx8 is in its history),
whose LICENSE.txt says:

```
Game Maker 8.2 Project

(c) 2023 renex

    This software is provided 'as-is', without any express or implied
    warranty.  In no event will the authors be held liable for any damages
    arising from the use of this software.

    Permission is granted to anyone to use this software for any purpose,
    including commercial applications, and to alter it and redistribute it
    freely, subject to the following restrictions:

    1. The origin of this software must not be misrepresented; you must not
       claim that you wrote the original software. If you use this software
       in a product, an acknowledgment in the product documentation would be
       appreciated but is not required.

    2. Altered source versions must be plainly marked as such, and must not be
       misrepresented as being the original software.

    3. This notice may not be removed or altered from any source distribution.


    renex
    ultimate.omicron@gmail.com
```

## GameMaker 8.2's joystick extension (gm82joy)

What its functions answer when there's no joystick is used in `OpenGMK/gm8emulator/src/gm82/windows.rs`. From
https://github.com/GM82Project/gm82joy, whose LICENSE.txt says:

```
(c) 2021 renex, skyfloogle

    This software is provided 'as-is', without any express or implied
    warranty.  In no event will the authors be held liable for any damages
    arising from the use of this software.

    Permission is granted to anyone to use this software for any purpose,
    including commercial applications, and to alter it and redistribute it
    freely, subject to the following restrictions:

    1. The origin of this software must not be misrepresented; you must not
       claim that you wrote the original software. If you use this software
       in a product, an acknowledgment in the product documentation would be
       appreciated but is not required.

    2. Altered source versions must be plainly marked as such, and must not be
       misrepresented as being the original software.

    3. This notice may not be removed or altered from any source distribution.


    renex
    ultimate.omicron@gmail.com
```

## gm8runner

Another runner for GameMaker 8 games, in C++: https://github.com/cubeww/gm8runner. Used in `OpenGMK/`:

- `gm8exe/src/upx.rs`: unpacking of packed exes (the NRV decoder and the filter)
- `gm8emulator/src/render/d3d9_shader.rs`: how the two halves of a translated shader fit together
- `gm8emulator/src/gm82/buffers.rs`, `net.rs`, `gltf.rs` and `windows.rs`: how the functions of gm82buf, gm82net,
  gm82gltf and gm82drag behave
- `gm8emulator/src/gml/resource_files.rs`: the layout of .gmspr and .gmbck files
- `gm8emulator/src/game/pathfinding.rs` and some functions in `gml/kernel.rs`: how the original runner behaves

Its LICENSE says:

```
MIT License

Copyright (c) 2026 gm8runner contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## In the public domain

- The LZMA decoder in `OpenGMK/gm8exe/src/upx.rs` follows Igor Pavlov's LZMA specification.
- The reverb in `OpenGMK/gm8emulator/src/game/audio/effects.rs` has the tuning of Freeverb, by Jezar at Dreampoint.

## Written without the original's code

These stand in for extensions whose code can't be used here, because its licence doesn't fit IWannaOpen's or there is
none. They were written from public manuals and from what games do with them, and nothing was taken from the extensions:

- ExtremePhysics (LGPL), by Maarten Baert: `OpenGMK/gm8emulator/src/gm82/physics.rs` and `physics/`
- N_Menu and GM Windows Dialogs: `OpenGMK/gm8emulator/src/gm82/menus.rs` and `dialogs.rs`
