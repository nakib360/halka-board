#!/usr/bin/env python3
"""Generate EmojiData.kt from Unicode emoji-test.txt (15.1).

Usage: python3 tools/gen_emoji.py /path/to/emoji-test.txt
Download: https://unicode.org/Public/emoji/15.1/emoji-test.txt

Base emojis = fully-qualified, skin-tone variants excluded from the grid;
variants are stored separately for the long-press skin-tone picker.
Component group (skin tones, hair styles) is excluded.
"""
import sys, collections

GROUPS = ["Smileys & Emotion","People & Body","Animals & Nature","Food & Drink",
          "Travel & Places","Activities","Objects","Symbols","Flags"]
TONES = {0x1F3FB,0x1F3FC,0x1F3FD,0x1F3FE,0x1F3FF}

def main(path):
    group=None; bases={g:[] for g in GROUPS}; variants=collections.defaultdict(list)
    base_by_norm={}
    entries=[]
    for line in open(path,encoding='utf-8'):
        line=line.strip()
        if line.startswith('# group:'):
            group=line.split(':',1)[1].strip(); continue
        if not line or line.startswith('#') or ';' not in line: continue
        cps_part,status=line.split(';',1)
        if 'fully-qualified' not in status or group not in GROUPS: continue
        cps=[int(x,16) for x in cps_part.split()]
        entries.append((group,cps))
    for group,cps in entries:
        if not (set(cps)&TONES):
            e=''.join(chr(c) for c in cps)
            bases[group].append(e)
            base_by_norm[''.join(chr(c) for c in cps if c!=0xFE0F)]=e
    unmatched=0
    for group,cps in entries:
        if set(cps)&TONES:
            e=''.join(chr(c) for c in cps)
            norm=''.join(chr(c) for c in cps if c not in TONES and c!=0xFE0F)
            base=base_by_norm.get(norm)
            if base: variants[base].append(e)
            else:
                # two-tone combos (handshake/holding-hands) have no single
                # base; put them in the grid so every emoji is reachable
                bases[group].append(e); unmatched+=1
    total=sum(len(v) for v in bases.values())
    tone_total=sum(len(v) for v in variants.values())
    out=[]
    out.append('package com.nakib.halkaboard\n')
    out.append('/** Categorized emoji set generated from Unicode Emoji 15.1 emoji-test.txt')
    out.append(' *  (fully-qualified; regenerate with tools/gen_emoji.py).')
    out.append(f' *  {total} base emojis in the grid + {tone_total} skin-tone variants')
    out.append(' *  reachable via long-press picker. Stored as space-separated')
    out.append(' *  strings; split once lazily per category. */')
    out.append('object EmojiData {')
    out.append('    val categoryNames = arrayOf(' + ', '.join(f'"{g}"' for g in GROUPS) + ')')
    out.append('    private val raw = arrayOf(')
    for g in GROUPS:
        out.append(f'        // {g} ({len(bases[g])})')
        out.append('        "' + ' '.join(bases[g]) + '",')
    out.append('    )')
    out.append('    /** base emoji -> skin-tone variants (long-press picker) */')
    out.append('    val toneVariants: Map<String, List<String>> = mapOf(')
    for base in sorted(variants, key=lambda b: [e for g in GROUPS for e in bases[g]].index(b) if b in [e for g in GROUPS for e in bases[g]] else 99999):
        vs=' '.join(variants[base])
        out.append(f'        "{base}" to "{vs}".split(\' \'),')
    out.append('    )')
    out.append('''    private val cache = arrayOfNulls<List<String>>(raw.size)
    fun emojis(category: Int): List<String> {
        cache[category]?.let { return it }
        val list = raw[category].split(' ')
        cache[category] = list
        return list
    }
    fun count(category: Int): Int = raw[category].count { it == ' ' } + 1
    val totalCount: Int get() = raw.sumOf { it.count { c -> c == ' ' } + 1 }
    val toneVariantCount: Int get() = toneVariants.values.sumOf { it.size }
}''')
    dest='app/src/main/java/com/nakib/halkaboard/EmojiData.kt'
    open(dest,'w',encoding='utf-8').write('\n'.join(out)+'\n')
    for g in GROUPS: print(g,len(bases[g]))
    print('base total',total,'tone variants',tone_total,'tone bases',len(variants),'unmatched',unmatched)
    print('grand total reachable',total+tone_total)

if __name__=='__main__':
    main(sys.argv[1] if len(sys.argv)>1 else '/tmp/emoji-test-15.1.txt')
