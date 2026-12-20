# Bijoy converter attribution

The limited `SutonnyDigitsMapping` and `SutonnyBasicConverter` use correspondences documented in
[BanglaKit converter](https://github.com/banglakit/converter) revision
`6998d98ba514e6914cbcda474b75e44332990378`. BanglaKit identifies the inverted
Bijoy dictionary from `src/avro/resources/dictionary.py` in
[avro.py](https://github.com/hitblast/avro.py) as its source. The copy of
avro.py inspected for this project is at revision
`0df78f4f9067216cca0358ab796243684971dc53`. BanglaKit's mapping cites the
source file without pinning the avro.py commit used for the derivation. The
MIT option is selected for both sources. The avro.py `NOTICE` records the
choice between MIT and Apache 2.0.

`SutonnyMjConverter` and `SutonnyMjTable` adapt the same pinned BanglaKit
revision. The Java table follows
`crates/banglakit-core/data/bijoy/mapping.toml` and reproduces 268 key-value
pairs in Java.
The separately attributed extended Linux IME entries are outside this port.
The conversion order follows `crates/banglakit-core/src/transliterate.rs`
and `normalize.rs`, including the reph ordering BanglaKit credits to
avro.py's `rearrange_bijoy_text`. Repository-specific Java code handles
explicit selection, whitespace and unresolved words, including detached
signs and an isolated pilcrow. These behaviors do not change the provenance
of the adapted ordering or table. Both copyright notices below share the
same MIT permission text and disclaimer.

## BanglaKit converter MIT notice

Copyright (c) 2025 Aniruddha Adhikary

## avro.py MIT notice

Copyright (c) 2022-2025 Anindya Shiddhartha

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
