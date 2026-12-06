# Expected size of the confirmatory run

From the pilot (configuration `deepseek-lead`): 570 tasks, repetitions per arm {'A': 1, 'S': 1, 'B': 2, 'C': 2} = 3420 runs, 16 at a time.

| arm | model calls / run | tokens / run | mean wall seconds / run (pilot, 12 at a time) | runs | calls | tokens |
|---|---|---|---|---|---|---|
| A  none (pass-through hook) | 12.0 | 39533 | 177 | 570 | 6821 | 22.5M |
| S  MasDrift Source defense | 14.2 | 50186 | 224 | 570 | 8094 | 28.6M |
| B  generic brief review | 17.9 | 68134 | 309 | 1140 | 20444 | 77.7M |
| C  contract-fidelity review | 16.3 | 53673 | 302 | 1140 | 18544 | 61.2M |

Compiling the contracts adds one call per task (570 calls, several thousand reasoning tokens each).

Total: about 54473 model calls and 190M tokens. Wall time at 16 runs at a time: about 16.1 hours (sum of run times 257 hours / 16).
