# 按号段分配 sequence ID

[返回 README](../README.md)

## 接口和假设

保留现有的调用方式。一个 supplier 绑定一个 sequence name 和正数 batch size，多个线程可以共享同一个 supplier。

```text
SequenceSupplier.getNext() -> ID
RemoteCounter.addAndGet(sequenceName, count) -> inclusive upper bound
```

远端对同一个 sequence 原子地增加 `count`，然后返回新值 `upper`。这次分配覆盖 `[upper - count + 1, upper]`。远端需要在提交增量前检查数值上限，避免计数回绕。如果现有 RPC 只支持加一，第一步是确认能否扩展远端接口。供应方通过这个接口使用远程 counter，测试里可以接一个可控的 fake。

| 保证 | 含义 |
| --- | --- |
| 唯一性 | 远端给同一个 sequence 的各个号段互不重叠，本地每个 ID 只会被领取一次。 |
| 单个 supplier 的单调性 | 按领取发生的顺序递增。重叠的调用可能因线程调度而以不同顺序返回。 |
| 跳号 | 允许。进程退出后，已分配但未使用的 ID 可以直接丢弃。 |
| 跨实例的顺序 | 需要另行确认。一个实例持有较大的号段时，可以先返回较大的 ID。 |

## 本地领取和按需补号

本地最多保存一个活动号段。状态包括当前号段的上界和发号游标。初始状态为空。

1. 还有号时，在锁内推进游标并返回领取的 ID。
2. 号段为空或已耗尽时，在锁内发起 RPC，成功后安装新号段并领取第一个 ID。
3. 其他线程等待同一把锁。进入临界区后按当时的状态决定是本地领取还是发起补号。

补号只由**遇到空号段的取号调用**触发。假设当前只剩 `2000`，A 领走它时无需 RPC。B、C 都需要取号时，先拿到锁的线程发 RPC，另一个线程拿到锁后从新号段领取。如果新段已经被领完，它可以发起下一次补号。一个 supplier 同时最多有一次 refill RPC。

```mermaid
sequenceDiagram
    participant A as caller A
    participant B as caller B
    participant S as SequenceSupplier (lock)
    participant C as RemoteCounter
    A->>S: getNext()，号段已耗尽
    activate S
    S->>C: addAndGet(name, batchSize)
    B->>S: getNext()，在锁上等待（BLOCKED）
    C-->>S: upper = U
    S-->>A: U − batchSize + 1
    deactivate S
    S-->>B: U − batchSize + 2（本地领取，无 RPC）
```

当前实现把远程调用放在锁内，便于验证整个状态转换。代价是等待补号的线程会阻塞，每次补号都让所有并发调用方等一次完整的 RPC。单次远程调用应有超时，当前代码还没有加。超时或报错时，保留空或耗尽状态，把错误交给发起补号的调用。随后进来的调用可以再次尝试。若远端实际已成功分配而客户端没收到响应，该号段会被跳过。允许跳号的前提也让退出时可以丢弃余号，暂时没有回收需求。

## CAS 什么时候值得加

先用 mutex 基线验证线程安全，再看本地领取是否因锁竞争出现瓶颈。需要优化时，可以让每个号段拥有不可变的上界和自己的原子游标。一次读取拿到同一个号段对象，确保 CAS 操作的游标与范围检查使用同一段数据。

领取时先检查是否还有号，再用 CAS 认领。CAS 失败后重试检查。遇到耗尽时进入 refill mutex，用同样的原子领取操作重新检查当前状态。若另一线程已补号并仍有余号，直接领取。若仍为空或耗尽，才发 RPC。新号段要作为一个对象安全发布，保证后续线程看到完整状态。

## 验证

| 场景 | 观察结果 | 实现 |
| --- | --- | --- |
| 冷启动并刚好领完一段 | 第一次取号发一次 RPC。领走最后一个 ID 时，RPC 次数仍为一次。 | `Main`、`RefillFailureDemo` |
| 空段上的并发补号 | 让 fake counter 卡住第二次 RPC，同时让多个调用到达耗尽边界。控制新段大小足够覆盖所有调用，放行后核对只补了一次，每个调用拿到不同的 ID。 | `ConcurrentRefillDemo` |
| 补号失败后恢复 | 补号报错时调用方收到原始错误，本地状态不变，随后取号重新补号。分两种：counter 尚未推进，以及 counter 已推进但响应丢失（该号段被跳过）。 | `RefillFailureDemo` |
| 同一 sequence 的两个 supplier | 共用一个原子 fake counter，检查两个 supplier 领到的号段互不重叠，分别按自己的领取顺序递增。 | 尚未实现 |

测量时先用同一个 fake counter 对比逐号 RPC 和批量 RPC。固定远程延迟，分别看 RPC 次数、吞吐量和整体延迟分位数，再区分本地领取与等待补号的耗时。若 batch size 为 1,000、每次 RPC 100 ms，完整使用一个号段的摊销 RPC 开销是每个 ID 0.1 ms。触发或等待补号的调用仍会承受约一次完整 RPC 的延迟。`RangeAllocationSimulation` 按这个方式测量，结果见 [README](../README.md#results)。
