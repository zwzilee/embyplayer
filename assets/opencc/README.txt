OpenCC offline dictionary data used by BP PLAYER

Upstream: https://github.com/BYVoid/OpenCC
Tag: ver.1.1.9
Commit: 556ed22496d650bd0b13b6c163be9814637970ae
License: Apache-2.0 (full upstream LICENSE included in this directory)

Files are the verbatim UTF-8 upstream data/dictionary/*.txt, stored using
reproducible gzip -n (no filename or timestamp). No entries were shortened.

STCharacters.txt: 3980 entries, 34353 uncompressed bytes
STPhrases.txt: 49096 entries, 1004897 uncompressed bytes
TSCharacters.txt: 4113 entries, 34627 uncompressed bytes
TSPhrases.txt: 278 entries, 5181 uncompressed bytes
Total: 57467 entries, 1079058 uncompressed bytes

SHA-256 (packaged compressed assets):
317ddf7f1acd70edd76f285f8336a3c7c90f2961da490680e4a5902e9723d425 STCharacters.txt.gz
d29a4624f20642c106533d732856c1daaa941816980f1dd691c85bb45f39568f STPhrases.txt.gz
736a9416b7ac2c8f5e811c5a588b304f6eb4aa1cbcd876bf76d468ee35b7c1bc TSCharacters.txt.gz
53c460030ccc990060fc395c2a2ace8bc281df0f9c0c909848712413dfe1080a TSPhrases.txt.gz

ChineseConverter.java is a Java-only, longest-forward phrase matcher using the
first official alternative. It does not claim to implement OpenCC's native
mmseg segmentation or to produce byte-for-byte identical results on ambiguous
boundaries. Target is OpenCC standard Traditional Chinese, not Taiwan/Hong Kong
regional vocabulary. For example standard s2t converts 面条 to 麪條.

Copyright (c) 2010-2024 the OpenCC contributors.
