#!/usr/bin/env bash
# Differential test: HalkaBoard Rust Avro engine vs jsAvroPhonetic.
# Requires node and a clone of https://github.com/torifat/jsAvroPhonetic
# at /tmp/jsAvroPhonetic (or set JSAVRO_DIR).
set -euo pipefail
cd "$(dirname "$0")/.."
JSAVRO_DIR="${JSAVRO_DIR:-/tmp/jsAvroPhonetic}"
node -e "const fs=require('fs'); eval(fs.readFileSync(process.env.JSAVRO_DIR+'/src/avro-lib.js','utf8')); const lines=fs.readFileSync('tools/avro_corpus.txt','utf8').trimEnd().split('\n'); fs.writeFileSync('/tmp/avro-ref.txt', lines.map(l=>OmicronLab.Avro.Phonetic.parse(l)).join('\n')+'\n');" JSAVRO_DIR="$JSAVRO_DIR"
(cd rust-core && cargo run -q --example avro_cli < ../tools/avro_corpus.txt > /tmp/avro-ours.txt)
paste tools/avro_corpus.txt /tmp/avro-ref.txt /tmp/avro-ours.txt | awk -F'\t' '$2!=$3' > /tmp/avro-mismatch.txt || true
echo "corpus: $(wc -l < tools/avro_corpus.txt)  mismatches: $(wc -l < /tmp/avro-mismatch.txt)"
echo "mismatches (expected: only intentional common-word overrides) in /tmp/avro-mismatch.txt"
