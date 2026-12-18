# Third-party licenses

## jsAvroPhonetic (Avro Phonetic pattern table)

The Avro phonetic pattern table in `rust-core/src/avro_data.rs` and the
pattern-matching algorithm in `rust-core/src/lib.rs` are ported from
**jsAvroPhonetic** by OmicronLab
(https://github.com/torifat/jsAvroPhonetic), the canonical Avro
Phonetic scheme, used under the **Mozilla Public License 1.1**.
The full MPL-1.1 text is available at http://www.mozilla.org/MPL/
and in the upstream repository (`MPL-1.1.txt`).

Original Code: jsAvroPhonetic. Initial Developer: Rifat Nabi.
Copyright (C) OmicronLab (http://www.omicronlab.com). All Rights Reserved.

HalkaBoard's common-word overrides (e.g. `acho` -> আছো, `dhaka` -> ঢাকা)
are layered on top of the reference engine and are original to this
project.

## Lucide icons

Functional-key icons use path data from **Lucide**
(https://lucide.dev), ISC licensed.

ISC License (Lucide):

Permission to use, copy, modify, and/or distribute this software for
any purpose with or without fee is hereby granted, provided that the
above copyright notice and this permission notice appear in all
copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL
WARRANTIES WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE
AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL
DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR
PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER
TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR
PERFORMANCE OF THIS SOFTWARE.

A copy of this file ships inside the APK
(`assets/THIRD_PARTY_LICENSES.md`) so the notices travel with the
binary distribution. MPL-1.1 source for the Avro pattern table is
available in this repository (`rust-core/src/avro_data.rs`,
`rust-core/src/lib.rs`) and from the upstream jsAvroPhonetic project.
