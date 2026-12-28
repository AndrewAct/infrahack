# Simple Object Storage 设计

[返回 README](../README.md)

## 接口与语义

存储面向已经认证的调用者。`ObjectStorageService` 收到调用者 ID，按调用者在目标对象上获得的权限做授权。目录写入方法由可信调用方管理用户、组和成员关系。

| 操作 | 条件 |
| --- | --- |
| `createObject` | 已登记的用户可以创建对象，并成为它唯一的 owner。 |
| `getObject`、`readLatest`、`readVersion`、`listVersions` | `READ`。 |
| `appendVersion` | `APPEND_VERSION`。成功会生成下一号版本，即使内容和上一版相同。 |
| `listGrants`、`listUsersWithAccess` | `VIEW_ACCESS`。 |
| `grantAccess`、`revokeAccess` | `MANAGE_ACCESS`。设置 grant 会替换该 principal 之前的角色。 |
| `listAccessibleObjects` | 返回调用者通过 ownership、直接授权或组授权可见的对象。 |
| `findDuplicateCandidates` | 源对象上的 `FIND_DUPLICATES`。使用源对象最新版的 SHA-256 匹配其他对象的任意版本，结果限于调用者有 `READ` 的对象。 |

授权给出的是角色，每个角色是一组权限：

| 角色 | 权限 |
| --- | --- |
| `VIEWER` | `READ` |
| `EDITOR` | `READ`、`APPEND_VERSION` |
| `ADMIN` | 全部权限，包括以后新增的。Owner 始终持有 `ADMIN`。 |

操作只检查自己需要的那项权限，不比较角色高低，所以规则不依赖角色的排序。新增一个不是其他角色超集的角色，比如只能读内容和查看授权的 `AUDITOR`，只需在 `Role` 里加一个常量；测试的策略表也要加一行，否则测试失败。每个角色都必须包含 `READ`，因为 `listAccessibleObjects` 和 `listUsersWithAccess` 把任何授权都算作可见，测试会检查这一点。

存在多条授权时，权限取并集：任一直接授权或组授权给出所需权限即可。现有三个角色层层包含，所以结果等同于取最高角色。撤掉直接授权后，组授权仍可能生效。Owner 的 `ADMIN` 角色随对象一起创建，不能变更。`listGrants` 返回直接授权的用户和组，`listUsersWithAccess` 展开当前组成员并对用户去重。Checksum 搜索按对象去重，同一对象有多个匹配版本时只返回一次。

异常按调用方该如何处理来分类。`null` 参数抛 `NullPointerException`，其余失败如下：

| 异常 | 含义 |
| --- | --- |
| `IllegalArgumentException` | 参数不合法：空名称或空 ID、页大小越界、负游标，或试图修改 owner 的授权。 |
| `UnknownPrincipalException` | 调用者、被授权者或组成员没有在目录中登记。 |
| `NotFoundException` | 对象不存在，或对象没有这个版本号。 |
| `AccessDeniedException` | 调用者已登记、对象也存在，但没有任何授权给出所需权限。 |

## 类与职责

```mermaid
classDiagram
    class ObjectStorageService {
        +createObject(ownerId, name, bytes) StoredObject
        +readVersion(userId, id, number) ObjectVersion
        +appendVersion(userId, id, bytes) ObjectVersion
        +grantAccess(actorId, id, principal, role)
        +listAccessibleObjects(userId, after, limit) Page
        +listGrants(actorId, id, after, limit) Page
        +findDuplicateCandidates(actorId, sourceId, after, limit) Page
        -requirePermission(userId, id, permission) StoredObject
    }
    class ObjectCatalog {
        -objects by ID
        -versions by object
        -object IDs by checksum
    }
    class AccessIndex {
        -registered users and groups
        -memberships in both directions
        -grants by object and by principal
        +allows(user, objectId, permission) boolean
    }
    class StoredObject {
        <<record>>
        +UUID id
        +String name
        +String ownerId
        +Instant createdAt
    }
    class ObjectVersion {
        <<record>>
        +UUID objectId
        +int versionNumber
        +String createdBy
        +Instant createdAt
    }
    class ObjectContent {
        -copied bytes
        +checksum() Checksum
    }
    class Checksum {
        <<record>>
        +Algorithm algorithm
        +String hex
    }
    class Principal {
        <<record>>
        +Type type
        +String id
    }
    class Role {
        <<enumeration>>
        VIEWER
        EDITOR
        ADMIN
        +permits(permission) boolean
    }
    class Permission {
        <<enumeration>>
        READ
        APPEND_VERSION
        VIEW_ACCESS
        MANAGE_ACCESS
        FIND_DUPLICATES
    }
    ObjectStorageService --> ObjectCatalog
    ObjectStorageService --> AccessIndex
    ObjectCatalog o-- StoredObject
    ObjectCatalog o-- ObjectVersion
    ObjectVersion "1..*" --> "1" StoredObject : objectId
    ObjectVersion *-- ObjectContent
    ObjectContent *-- Checksum
    AccessIndex ..> Principal
    AccessIndex ..> Role
    Role o-- Permission
```

`ObjectStorageService` 是唯一的公开入口，负责加锁；所有对象操作都经过 `requirePermission` 做授权检查。`ObjectCatalog` 保存对象、版本和 checksum 索引，`AccessIndex` 保存用户、组、成员关系和授权。`StoredObject` 不持有版本列表，也不持有用户列表：版本通过 `objectId` 指向对象，授权是 `AccessIndex` 里的关系，所以版本和授权再多，对象本身的大小也不变。`ObjectContent` 和 `Checksum` 是值对象，按值判断相等。

## 数据模型与索引

| 数据 | 键与约束 |
| --- | --- |
| `StoredObject` | UUID、名称、owner ID、创建时间。名称可重复。 |
| `ObjectVersion` | `(objectId, versionNumber)` 唯一。版本包含写入者、写入时间和 `ObjectContent`。版本从 1 开始，按追加顺序连续递增。 |
| `ObjectContent` | 写入时复制 byte array 并计算 `Checksum`，读取时返回副本。字节相同即相等。空内容合法。 |
| `Checksum` | 算法加十六进制摘要，目前只有 SHA-256。算法是值的一部分，不同算法的摘要不会相等，也不会落进同一个查重索引项。 |
| Grant | `(objectId, principalType, principalId)` 唯一。用户 ID 和组 ID 各有独立命名空间。 |
| Membership | `(groupId, userId)` 唯一，用于两个方向的查找。 |

每个版本都是完整快照。按对象存放的版本序列末尾就是最新版，历史版本可按版本号定位。独立的 checksum 索引由 `Checksum` 映射到有序对象 ID，收录所有历史版本的摘要。

```mermaid
flowchart LR
    U[User ID] --> P[Direct principal and group memberships]
    P -->|principal → object IDs| L[Accessible objects]
    O[Object ID] -->|object → grants| G[Users and groups]
    G -->|group → members| M[Effective users]
    O --> V[Ordered versions]
    V --> C[SHA-256 → matching object IDs]
```

所有列表使用排他游标，页大小为 1 到 100。对象按 Java UUID 自然顺序排序，版本按版本号排序，grant 按 principal 类型和 ID 排序，用户按 ID 排序。每次调用看到锁内的一致状态。翻页之间可以发生写入，排序在已有游标之前的新记录不会出现在后续页。

## 并发与失败语义

`ObjectStorageService` 使用同一个 monitor 保护 catalog 和权限索引。创建同时发布对象、首版、checksum 条目和 owner grant。追加在锁内完成权限判断、分配版本号和更新两个对象索引。组成员变更、授权变更和读取经过同一把锁。因此两个同时追加的请求会各得到一个版本，授权撤销生效后的请求按新权限检查。

内容复制和哈希在进锁之前完成，版本快照的对外读取副本也由调用者在锁外取得。空参数、非法页大小和未知主体等验证错误会在状态变更前抛出。调用发生重试时，创建会产生新对象，追加会产生新版本。需要幂等时，可将调用者、请求键和原始结果与版本变更放在同一个事务内。进程退出会丢失内存状态。

## 查询成本与演进

列出用户可访问的对象时，从直接 principal 与所属组的有序 grant 索引按游标起读。每路最多读取 `limit + 1` 项，通过一个最多 `limit + 1` 项的有序集合归并去重。展开对象的有效用户时，对直接用户和组成员做同样的归并。若有 `k` 路索引、页大小为 `p`，有序索引定位后至多检查 `O(kp)` 条候选，归并工作内存为 `O(p)`。组数或反查对象的 grant 数仍会拉高耗时。Checksum 查询从单个摘要的索引范围起读，可见结果稀少时可能扫过许多候选。

关系库版本可以用 `UNIQUE (object_id, version_number)` 保证版本号唯一，在同一事务插入版本并推进对象的当前版本指针。授权需要两个方向的索引 `(object_id, principal_type, principal_id)` 和 `(principal_type, principal_id, object_id)`。成员关系需要 `(group_id, user_id)` 和 `(user_id, group_id)`。高访问扇出时，可按 principal 分区授权记录，再评估反向索引或物化访问表的写入成本。二进制内容可移到独立 blob 层。SHA-256 命中是候选，如果调用方需要确认字节相等，可以比对内容长度与实际字节。

同步调用由调用方提供线程。存储层的分页限制结果大小，内部没有任务队列。监视器会串行化不同对象上的读写。关于线程数、延迟和 JFR 的复现实验见 [验证与运行时观察](validation.md)。
