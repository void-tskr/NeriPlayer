# Prologue 1.7.0 cognition reference notice

The 1.7.0 cognition implementation (`PrologueHerCognitionModels.kt`,
`PrologueHerCognitionEngine.kt`, `PrologueHerCognition.kt`,
`PrologueHerCognitionMigration.kt`) is an independent Kotlin adaptation for
Prologue's StateCoordinator / Scope / encrypted State / Sleep architecture.
It is not a copy of, or a runtime dependency on, the upstream JavaScript.

## Fixed reference

- Repository: `dafeiyu1342/lianxi`
- Commit: `c2e5126e4c595a6ed6d939630ee5cdfd7b2bd78c`
- Files consulted at that fixed commit:
  `engine/src/emotion/emotion.js`, `engine/src/emotion/neurochem.js`,
  `engine/src/emotion/experience.js`, `engine/src/emotion/judge.js`,
  `engine/src/emotion/appraise.js`, `engine/src/emotion/psyche.js`,
  `engine/src/self/self.js`, `engine/src/loop/sleep.js`.
  `engine/src/loop/desire.js`, `engine/src/loop/boredom.js` and
  `engine/src/loop/loop.js` were inspected only to define the 1.7/1.8 boundary
  and were **not** implemented in 1.7.0.

## Retained upstream notices

Lianxi's `LICENSE` and `THIRD_PARTY_NOTICES.md` state that Lianxi is MIT-based
with an added non-commercial restriction, and that upstream MIT notices must be
retained. The relevant text is reproduced below for attribution; it does not
change the license of NeriPlayer's own code.

### Lianxi

```
License: MIT-based, with an added non-commercial restriction

Copyright (c) 2026 Lianxi contributors

本项目的代码采用 MIT 许可，但附加以下非商业用途约束：
本项目及其衍生品仅供非商业用途，禁止用于任何商业、盈利、收费场景。

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction (except the non-commercial restriction above),
including without limitation the rights to use, copy, modify, merge, publish,
distribute, and sublicense copies of the Software, and to permit persons to whom
the Software is furnished to do so, subject to the following conditions:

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

Lianxi's `THIRD_PARTY_NOTICES.md` attributes the emotion/neurochem/psyche/self
and Sleep replay mechanisms to **xuqiongshu** by 源墨衍, MIT:

```
MIT License

Copyright (c) 2026 源墨衍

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

## Implementation boundary statement

Prologue's implementation uses its own constants, data classes, deterministic
elapsed-time helpers, Scope-isolation checks, State migration/encryption,
Coordinator commit path, ERASURE hook and existing seven-phase Sleep
orchestrator. Affective values are role-simulation parameters only, not
medical or physiological measurements. Desire, boredom, autonomous desire
loops, action intents and proactive contact are excluded from 1.7.0.
