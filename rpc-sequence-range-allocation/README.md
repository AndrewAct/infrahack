# RPC Sequence Range Allocation

A sequence supplier hands out IDs for a named sequence. The source of truth is a remote counter whose `addAndGet` RPC takes about 100 ms, so calling it once per ID makes every request wait a full RPC.

This module implements **segment-based ID allocation** (also called range or block allocation). One atomic RPC reserves a contiguous segment, and the supplier issues IDs from it locally. If `addAndGet("orders", 1000)` returns `2000`, the supplier owns `[1001, 2000]`. Hibernate's pooled optimizer, Oracle's sequence `CACHE`, and the segment mode of Meituan's Leaf use the same technique.

```mermaid
flowchart LR
    T[caller threads] -->|getNext| S["SequenceSupplier<br/>synchronized · lastIssued · upper"]
    S -->|segment has IDs| L["claim ++lastIssued<br/>local, no RPC"]
    S -->|segment exhausted| R["addAndGet(name, batchSize)<br/>one RPC, lock held"]
    R --> C[("RemoteCounter<br/>atomic fetch-and-add")]
    C -->|new upper U| N["install segment<br/>(U − batchSize, U]"]
    N --> L
```

Refill is on demand: only a caller that finds the segment exhausted issues the RPC, while holding the lock, so each supplier has at most one refill in flight. Callers that arrive meanwhile wait, then claim from the new segment.

```text
java/rpc-sequence-range-allocation/src/io/infrahack/sequence/
├── RemoteCounter, InMemoryRemoteCounter   # counter contract + in-memory fake
├── SequenceSupplier                       # segment cursor + on-demand refill
├── Main                                   # sequential refill trace
├── ConcurrentRefillDemo                   # two callers share one refill
├── RefillFailureDemo                      # failure before commit, lost response after commit
└── RangeAllocationSimulation              # direct RPC vs segment allocation
```

## Guarantees

- **Unique:** the counter returns disjoint segments, and the lock lets each ID inside a segment be claimed once.
- **Increasing per supplier**, in claim order.
- **Gaps allowed:** a crash drops the rest of the segment, and a refill whose response is lost after the counter advanced skips that segment. Unused IDs are never handed back, because reissuing a smaller ID later would break ordering.
- **Not ordered across suppliers:** an instance holding a higher segment can issue larger IDs first.

See the [design notes](docs/design.md) for the counter contract and failure semantics.

## Results

1,200 requests from 8 worker threads against a 100 ms simulated RPC (`RangeAllocationSimulation`):

| Mode | RPCs | Elapsed | p50 | Max |
| --- | --- | --- | --- | --- |
| Direct RPC per ID | 1,200 | 15.52 s | 103.7 ms | 105.4 ms |
| Segment allocation, batch 1,000 | 2 | 0.206 s | 0.0008 ms | 105.2 ms |

Batching amortizes the RPC but keeps it in the tail: each refill makes every concurrent caller wait one full RPC (12–13 of 1,200 requests per run).

## Run

```bash
cd java/rpc-sequence-range-allocation
javac -d out src/io/infrahack/sequence/*.java
java -cp out io.infrahack.sequence.RangeAllocationSimulation
```

## Next steps

- Add a timeout to the refill RPC; a hung counter currently blocks every caller.
- Prefetch the next segment in the background before the current one runs out.
- Demonstrate two suppliers sharing one counter.
