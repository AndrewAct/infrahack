# Simple Object Storage

[English](#english) · [中文](#中文)

## English

Simple Object Storage is a Java library for versioned binary objects with object-level access control. Each object has a stable UUID, a name, and one owner. Editing appends an immutable version, so a reader can retrieve both the latest content and any earlier version.

- `VIEWER` can read. `EDITOR` can also append. `ADMIN` can also manage grants, inspect access, and search for duplicates. The owner always has `ADMIN` access. Each role is a set of permissions, and each operation checks the one permission it needs instead of comparing roles.
- Direct grants and group grants add up: a user may perform an operation when any of their grants permits it. The service can page through a user's accessible objects, an object's grants, or the individual users who can access it.
- Duplicate discovery uses the latest version of a source object and can match an older version of another object. The caller must administer the source and be able to read each result. A SHA-256 match identifies a candidate.

### Run

From the repository root, with JDK 17 or newer.

```bash
cd simple-object-storage/java/simpleobjectstorage
javac --release 17 -d out $(find src -name '*.java')
java -cp out io.infrahack.simpleobjectstorage.Main
java -cp out io.infrahack.simpleobjectstorage.service.ObjectStorageServiceTest
java -cp out io.infrahack.simpleobjectstorage.StorageLoadDemo 8 160000
```

The demo reads the original `draft` after an editor has appended `published`, then shows both access directions and one duplicate candidate. The tests cover eight scenarios, including concurrent appends and every role calling every object operation. The load demo reports throughput and p50/p95/p99 for one and eight workers.

Start with `Main`, then follow `ObjectStorageService` into `ObjectCatalog` for versions and `AccessIndex` for permissions. The implementation uses in-process bytes and metadata, and accepts already-authenticated user IDs from the caller. State lasts for the lifetime of the service.

[Design](docs/design.md) · [Validation and JFR](docs/validation.md)

## 中文

Simple Object Storage 是一个 Java 库，提供二进制对象的版本管理和对象级权限。每个对象有稳定的 UUID、名称和唯一 owner。编辑时追加一个不可变版本，因此可以读取最新内容，也可以读取任意历史版本。

- `VIEWER` 可以读取，`EDITOR` 还可以追加版本，`ADMIN` 还可以管理授权、查看访问关系和查重。Owner 始终具有 `ADMIN` 权限。每个角色是一组权限，操作只检查自己需要的那项权限，不比较角色高低。
- 用户同时获得直接授权与所属组的授权时，权限取并集：任一授权给出所需权限即可。可以分页列出用户能访问的对象、对象上的授权，或能访问该对象的所有用户。
- 查重以源对象的最新版为准，可以匹配另一个对象的历史版本。调用者需要是源对象的管理员，并且能读取每个候选对象。SHA-256 相同的对象是候选。

### 运行

从仓库根目录执行，需要 JDK 17 或更新版本。

```bash
cd simple-object-storage/java/simpleobjectstorage
javac --release 17 -d out $(find src -name '*.java')
java -cp out io.infrahack.simpleobjectstorage.Main
java -cp out io.infrahack.simpleobjectstorage.service.ObjectStorageServiceTest
java -cp out io.infrahack.simpleobjectstorage.StorageLoadDemo 8 160000
```

Demo 中编辑者追加 `published` 后，仍然能读到原来的 `draft`，随后会展示两个方向的权限查询和一个查重候选。测试包含 8 个场景，覆盖并发追加，并让每个角色逐一调用每个对象操作。负载程序会输出 1 个和 8 个线程下的吞吐量及 p50/p95/p99。

代码可以从 `Main` 读起，沿着 `ObjectStorageService` 进入负责版本的 `ObjectCatalog` 和负责权限的 `AccessIndex`。内容和元数据保存在进程内，调用方传入已认证的用户 ID。服务实例退出时，数据随之消失。

[设计](docs/design.md) · [验证与 JFR](docs/validation.md)
