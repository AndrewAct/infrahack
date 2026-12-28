# 验证与运行时观察

[返回 README](../README.md) · [设计](design.md)

## 正确性

`ObjectStorageServiceTest` 覆盖了 8 个场景。

| 场景 | 验证内容 |
| --- | --- |
| 历史版本 | 修改输入数组与读出的数组，检查存储内容与 SHA-256 保持一致；相同字节的内容相等。越界版本号和不存在的对象抛 `NotFoundException`。 |
| 授权与撤销 | 验证对象级角色、组继承、角色覆盖、成员移除和 owner 权限保护。 |
| 权限矩阵 | 每个角色各用一个用户调用全部 10 个对象操作，成败必须与测试里的两张表一致：每个操作需要的权限、每个角色包含的权限。每个角色都包含 `READ`。没有授权的用户全部被拒，未登记的调用者在每个操作上都抛 `UnknownPrincipalException`。 |
| 用户到对象 | 交叉授予直接权限和组权限，验证游标遍历无重复、无遗漏。 |
| 对象到用户和组 | 验证授权分页、组成员展开、用户去重和撤销后的结果。 |
| 查重 | 匹配历史版本，排除源对象和不可读对象，同一候选只返回一次。 |
| 无效写入 | 未知主体抛 `UnknownPrincipalException`，非法参数抛 `IllegalArgumentException`。失败后目录及版本状态保持一致。 |
| 并发追加 | 6 个写线程各追加 100 次，读线程持续检查最新版可按版本号回读。最终版本号连续覆盖 1 到 601。 |

## 混合读写负载

按 [README](../README.md) 编译后，在 `java/simpleobjectstorage` 下运行以下命令。

```bash
java -cp out io.infrahack.simpleobjectstorage.StorageLoadDemo 8 160000
```

每种线程数先预热 20,000 次，再计时执行 160,000 次操作。每 8 次操作中，6 次读同一个对象的最新版，1 次向它追加 256 字节，1 次读取某个编辑者可见的 25 个对象中的第一页。每个线程同一时刻只发一个调用。程序检查主对象最终为 `v20001`，并输出吞吐量、p50、p95、p99 和最大延迟。

以下是 macOS arm64、JDK 25.0.2 上的一次本地运行。此负载用于观察共享 monitor 的开销，目标是看 p99 是否保持在 1 ms 内，以及新增线程是否提高吞吐量。结果会随 JIT、GC 和线程调度变化。

| 线程 | ops/s | p50 | p95 | p99 | 最终版本 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1 | 2,250,505 | 0.13 µs | 1.63 µs | 2.21 µs | 20,001 |
| 8 | 1,888,905 | 0.46 µs | 5.21 µs | 87.50 µs | 20,001 |

## 用 JFR 定位锁等待

在同一个 Java 目录运行。macOS 可以用 `export JAVA_HOME=$(/usr/libexec/java_home)` 找到包含 `jfr` 的 JDK。其他平台将 `JAVA_HOME` 设为本机 JDK 目录。

```bash
recording_dir=$(mktemp -d)
java "-XX:StartFlightRecording=filename=$recording_dir/object-storage.jfr,settings=profile,jdk.JavaMonitorEnter#threshold=0ms" \
  -cp out io.infrahack.simpleobjectstorage.StorageLoadDemo 8 160000
"$JAVA_HOME/bin/jfr" print --events jdk.JavaMonitorEnter --stack-depth 8 \
  "$recording_dir/object-storage.jfr" | less
```

在输出中查找 `monitorClass = io.infrahack.simpleobjectstorage.service.ObjectStorageService`，再读对应的 `stackTrace`。一次录制捕获了 7,377 条栈顶为 `readLatest` 的该 monitor 进入等待。这个栈帧对应 `ObjectStorageService.readLatest` 进入 `synchronized` 方法前的等待。录制中也出现了 `appendVersion` 和 `listAccessibleObjects`，它们进入的是同一把锁。`duration` 给出当次等待时间，帮助判断尾延迟里是否有锁竞争。`0ms` 阈值用来捕获短等待，吞吐量基线使用上面未启用录制的命令。
