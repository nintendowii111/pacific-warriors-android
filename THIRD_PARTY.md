# Third-party code

Nothing below is copied into this repository except the context lines of
`pcrecomp-pw.patch`; the build fetches the rest.

| Project | Used for | Licence |
|---|---|---|
| [pcrecomp](https://github.com/sp00nznet/pcrecomp), pinned at e3a44f0 | translating the program to C; Windows stand-ins | MIT (text below) |
| [SDL](https://github.com/libsdl-org/SDL) 2.32.8 | screen, input, sound | zlib |
| [SDL_ttf](https://github.com/libsdl-org/SDL_ttf) 2.24.0 and FreeType | text | zlib; FreeType License |
| Liberation fonts (from your system) | stand-ins for Windows fonts | SIL Open Font License |

The layout of the disc's installer, which `unpack_disc.py` reads with its own
code, was learned from [cicdec](https://github.com/Bioruebe/cicdec) (BSD
3-Clause) and from the installer itself.

## pcrecomp licence

```
MIT License

Copyright (c) 2026 sp00nz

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
