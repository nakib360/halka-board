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
