# 表达式求值(T2)—— 设计

> 状态:**设计稿,未实现**。日期:2026-10-26。
> 用户说「按照你建议来」,没有逐项讨论;下文凡标 **【我的决定】** 的,都是我替用户定的,请重点看。
> 标注约定沿用 MCP 设计稿:外部 API / 行为的论断标 **已验证** 或 **未验证 / 假设**,不互相升级。
> 「代码事实」指读 `server/` 源码(2026-10-26,`3e10db2`)得来,行号会漂移。

---

## 0. 要解决什么

今天在 Watch、Debug Console、hover、条件断点、logpoint 里能写的只有两种东西:

- **变量路径**:`user.name`、`params['id']`、`items[0].label`(`PathEvaluator`)
- **两个路径 / 字面量的比较**:`params.id == '5'`、`i > 3`(`Condition`)

调用、运算、闭包一律按名字拒绝(`method calls are not supported` / `operators are not supported`)。
这是 Grails 开发者日常最常撞上的墙,典型的写不了的东西(**我的推测**,没有向用户收集过真实例子):

| 想写的 | 为什么写不了 |
|---|---|
| `list.size()`、`name.length()`、`map.isEmpty()` | 调用 |
| `a + b`、`total * 2`、`!flag` | 运算符 |
| `x > 3 && user != null` | 组合条件 |
| `user?.name` | 安全导航(`?` 被当成运算符拒绝) |
| `params.int('id')`、`user.roles.find { it.name == 'ADMIN' }` | Groovy 方法 / 闭包 |
| `Book.findByTitle('x')`、`Book.count()` | GORM 动态方法 |

目标:让这些在**合适的地方**能求值,同时**不让调试器变得危险** —— 调试器在用户不知情时改了应用状态、
或者把应用卡死,比「写不了」更糟。

---

## 1. 代码事实(现状)

| 事实 | 位置 | 含义 |
|---|---|---|
| `onEvaluate` 只调 `PathEvaluator.evaluate`,不区分 `context` | `DebugSession.onEvaluate` | hover / watch / repl 现在走同一条路 |
| `Condition` 只解析一个比较运算符,两侧交给 `PathEvaluator` | `jdi/Condition.java` | `&&` / `\|\|` 不支持 |
| 读的一侧「一行代码都不跑」是已定架构决策;**唯一例外**是 `setVariable` 造装箱值时调 8 个 JDK 装箱类的 `valueOf`,`INVOKE_SINGLE_THREADED`,`WriteChecks` 把它钉死 | `jdi/ValueFactory.java:150`;`CLAUDE.md`「已定的架构决策」 | 本设计**要改这条决策**,必须用户明确同意(见 §7) |
| `invokeMethod` 会让线程先跑,之前取到的 `StackFrame` 全部作废;顺序必须是「先造值,再重新取帧,最后写」 | 设计文档 §7.8 | 求值后变量面板 / 帧句柄的失效要处理 |
| 停下来时是 `SUSPEND_ALL` | MCP 设计稿 §1 | 求值时其它线程全停;若表达式要的锁在别的线程手里 → 死锁 |
| 目标是 Groovy 应用,运行时里有 `groovy.lang.GroovyShell` | Grails 依赖 Groovy(**事实**);但 `GroovyShell` 类在停下时**是否已加载**未验证 | 不必把 Groovy 打进适配器 |

---

## 2. 目标 / 非目标 / 反目标

**目标**

1. Watch 和 Debug Console 能求值任意 Groovy 表达式(调用、运算、闭包、GORM)。
2. 条件断点、logpoint 的 `{表达式}` 能用完整表达式。
3. 不往 vsix 加依赖,适配器保持零第三方依赖。
4. Grails 7(Groovy 4)与 Grails 8(Groovy 5)都能用。

**非目标**(这一版不做)

- 赋值回写局部变量(`x = 5` 在 Debug Console 里不改帧里的 `x`;改值继续走 `setVariable`)。
- Watch 里改值(`setExpression`,已延后,不受本设计影响)。
- 表达式里的自动补全(DAP `completions`)。
- 纯 Java(非 Groovy)目标上的完整求值 —— 没有 Groovy 运行时就退回到第一阶段的能力。

**反目标**(做到了也算失败)

- **鼠标悬停就执行了代码。** hover 是自动触发的,用户没有「要求运行」。
- **应用被求值卡死,而调试器没有出路。**
- **用户不知道某个地方会执行代码。** 例如 Watch 每次停下都自动重算,如果里面写了 `list.remove(0)`,
  每停一次就删一个元素。
- 读的路径(变量面板、hover)行为发生任何回退。

---

## 3. 方案

### 比较过的做法

| 做法 | 说明 | 评价 |
|---|---|---|
| **A. 适配器内解释器** | 扩展现有解析器:运算符、`&&`/`\|\|`/`!`、`?.`、三元;少数「已知只读」的方法(`size()`、`length()`、`isEmpty()`)通过**读字段**实现,不调用 | 零风险、零依赖;但覆盖不了闭包、Groovy 方法、GORM,而且「已知只读方法」是个永远补不完的清单 |
| **B. 在目标 VM 里用它自己的 `GroovyShell` 编译执行** | 通过 JDI 在目标里 `new GroovyShell(classLoader, binding).evaluate(text)`,局部变量放进 `Binding` | 完整 Groovy 语义,零依赖;但要执行代码:副作用、死锁、帧失效、编译开销 |
| C. 适配器里带 `groovy-core` 编译,把字节码推进目标 | 旧文档(§10)设想的路子 | vsix 增加约 7 MB(旧文档数字,**未重测**);还要处理与目标 Groovy 版本不一致;不如 B |
| D. 借 vscode-java-debug 的求值 | 它靠 JDT,而 JDT 不认 `.groovy` —— 正是本项目存在的原因 | 不可行 |

### 【我的决定】A + B 分两阶段,按使用场景分开

| 场景(DAP `context`) | 第一阶段(A,不执行代码) | 第二阶段(B,目标里执行) |
|---|---|---|
| hover | ✅ | **永不**:hover 只走 A |
| Watch(`watch`) | ✅ | ✅,但见 §4.3 的「自动重算」限制 |
| Debug Console(`repl`) | ✅ | ✅ |
| 条件断点 | ✅(组合条件) | ✅,见 §4.4 的开销 |
| logpoint `{…}` | ✅ | ✅ |
| 变量面板 | 不涉及 | 不涉及(永远只读) |

理由:A 本身就有价值(`x > 3 && y != null`、`a + 1`、`user?.name` 都很常见),且风险为零,可以先发;
B 的风险集中在「执行代码」,只在用户**主动输入**的地方开。先 A 后 B,A 的解析器还是 B 的预检:
A 能答的就不进目标 VM,省一次编译、也少一次风险。

---

## 4. 设计

### 4.1 第一阶段:适配器内解释器(A)

把 `PathEvaluator` + `Condition` 合成一个小表达式解析器(手写递归下降,零依赖):

- 字面量:数字、字符串(单 / 双引号)、`true` / `false` / `null`
- 路径:沿用现有 `PathEvaluator` 的读法(局部变量 → `this` 字段 → 静态字段 → Grails scope)
- 运算:`+ - * / %`(数字;`String +` 拼接)、比较(沿用 `Condition` 的语义)、`&& || !`(短路)、
  三元 `?:`、Elvis `?:`、安全导航 `?.`
- 「已知只读」的取值,**只读字段,不调用**:`size()` / `isEmpty()`(`ArrayList`、`HashMap`、
  `LinkedHashMap` 等,`MapReader` 已能读这些内部结构)、`String.length()`
- 其它调用、闭包、赋值:报「需要在应用里执行代码」,并提示在 Debug Console 里写(第二阶段之后)

**Groovy 语义的取舍**【我的决定】:`==` 走 Groovy 的 `equals` 语义只能在 A 里**近似**(数字按值、
字符串按内容、其它按引用);遇到 A 无法确定的比较(两个任意对象),**报「需要执行代码才能比较」**,
不猜。

### 4.2 第二阶段:目标 VM 里求值(B)

**步骤**(每一步的 JDI API 是真实存在的;**组合起来能否跑通未验证**,见 §6 的 E0 spike):

1. 拿停下的线程 `T` 和帧 `F`。先把 `F` 的局部变量、`this` 都**读出来**(之后 `F` 会失效)。
2. 在目标里造一个 `groovy.lang.Binding`,把局部变量逐个 `setVariable(name, value)`;
   `Reference` 盒子**原样放进去**还是解包放进去,见下「待验证」。`this` 作为 `delegate` 或变量 `self`。
3. `ClassLoader` 用 `F` 所在类的 classLoader(`location().declaringType().classLoader()`),这样
   domain class、service 都能解析。
4. 在目标里 `new GroovyShell(loader, binding).evaluate(text)`,调用全部 `INVOKE_SINGLE_THREADED`。
5. 结果交给 `Variables.describeResult` 显示;异常以「表达式抛出了 `X: message`」返回,不是适配器错误。
6. 求值后**重新取帧**;本次停下发出去的变量句柄作废(与 §7.8 同理),必要时发 DAP `invalidated` 事件
   让客户端刷新(**VSCode 对它的支持未验证**)。

**`GroovyShell` 未加载怎么办**:先 `Class.forName("groovy.lang.GroovyShell", true, loader)`
(也是一次目标内调用)。

**纯 Java 目标**(没有 Groovy):检测不到 `groovy.lang.GroovyShell` → 只有第一阶段能力,报错说明原因。

### 4.3 安全与「不卡」

| 风险 | 控制 |
|---|---|
| hover 执行代码 | hover 永远只走 A,代码里硬性区分 `context` |
| Watch 每次停下自动重算,带副作用的表达式会反复执行 | 【我的决定】Watch 在第二阶段**默认也执行**(和 Java / Kotlin 调试器一致),但:① 设置 `grails.debug.evaluate.watchRunsCode`,默认 `true`,可关;② A 能答的不进目标;③ 文档写明。**这是最值得用户拍板的一条**(见 §7) |
| 死锁(表达式要的锁在别的被挂起线程手里) | 求值放在独立的工作线程里,带超时(【我的决定】默认 5 秒,可配置)。**JDI 没有取消正在进行的 `invokeMethod` 的 API**(已知的 JDI 限制,**未在本项目实测**);超时后的出路按顺序尝试:`ThreadReference.interrupt()`,仍不返回则告诉用户「求值卡住了,继续运行可解开」,并在用户点 Continue 时 `vm.resume()`。**这一条必须在 E0 里实测**,如果没有可靠出路,第二阶段要收窄范围 |
| 求值抛异常 / 触发异常断点 | 求值期间临时停用异常断点与行断点(否则表达式里的代码会在断点上停住,而线程正处在 invoke 里);结束后恢复。**JDI 在 invoke 期间遇到断点的行为未验证** |
| 改了应用状态 | 不可能完全防止;Debug Console 是用户主动输入,接受;Watch 见上 |
| 求值让 `StackFrame` 失效 | 见 4.2 第 6 步 |
| GORM 需要 session | 请求线程里通常有(open-session-in-view,**推测**);没有时 GORM 自己报错,原样返回 |

### 4.4 条件断点与 logpoint 的开销

第二阶段的条件每命中一次就要在目标里求值一次:编译 + 执行,**估计**几十到几百毫秒(未测)。
在循环里的条件断点可能让请求慢到超时。【我的决定】:

- A 能答的条件(比较、`&&`、`||`)永远走 A,不进目标。
- 进目标的条件:编译结果缓存(在目标里保留编译出的 `Script` 类引用,`disableCollection()`
  防止被回收;条件改了就丢弃)。
- 条件求值抛异常 → **停下来**并在 Debug Console 说明(沿用现有「看不懂的条件就停」的规则)。

### 4.5 与已定架构决策的关系

`CLAUDE.md` 写着「读的那一侧一行代码都不跑」,唯一例外是 `valueOf`。第二阶段要把这条改成:

> 读的一侧(变量面板、hover)一行代码都不跑。**用户主动输入的表达式**(Watch、Debug Console、
> 条件、logpoint)可以在目标里执行,且只能经由 `GroovyShell` 这一条路径;`WriteChecks` 那样的
> 测试钉住「hover 与变量面板从不 invoke」。

第一阶段**不改**这条决策。

---

## 5. 验证计划

- **第一阶段**:`verifyProtocol` 加解析器表(运算优先级、短路、`?.`、Elvis、字符串里的运算符字符、
  拒绝调用的措辞);e2e 在纯 Java 目标上:Watch `x + 1`、条件 `x > 3 && flag == false`、
  hover 不执行任何调用(复用 `WriteChecks` 那种「目标里跑过什么」的计数)。
- **第二阶段**:e2e 需要带 Groovy 的目标 —— 测试编译一个 Groovy 小目标,或者在 `dbgtarget8`
  上用脚本驱动 DAP 客户端:`list.size()`、`items.find { it > 1 }`、`ExampleService` 里调方法、
  表达式抛异常、超时(故意等一个被别的线程持有的锁)、求值后变量面板仍正确。
  Grails 7 与 8 都要跑 —— **目前没有 Grails 7 靶子**(forge 只给 8,见 `CLAUDE.md`),需要先解决。
- 真实 VSCode 窗口:Watch / Debug Console / hover 各一遍。

---

## 6. 任务拆分

| 编号 | 内容 | 依赖 | 状态 |
|---|---|---|---|
| E0 | **spike(丢弃型)**:在 `dbgtarget8` 停住时,用 JDI 在目标里 `new GroovyShell(loader, binding).evaluate("list.size()")`;同时实测:`GroovyShell` 是否已加载、`Reference` 进 `Binding` 的行为、超时 / 死锁时 `interrupt()` 是否能解开、invoke 期间撞上断点会怎样、编译耗时 | 无 | **已做**(2026-10-26,结果见 §8) |
| E1 | 第一阶段解析器(A),替换 `PathEvaluator` 入口与 `Condition`;按 `context` 分流 | 无,可与 E0 并行 | **已做**(2026-10-26,`jdi/Expression.java`;第一阶段不执行代码,所以还不需要按 `context` 分流) |
| E2 | E1 的测试与 e2e | E1 |
| E3 | 第二阶段求值器(B):`Binding` 构造、classLoader、调用、异常、帧失效 | E0 的结论 | **已做**(`jdi/TargetEvaluator.java`;另:闭包帧的捕获变量在闭包对象的字段里,要一并放进 `Binding`;纯 Groovy 程序里 `GroovyShell` 未加载,经 `Class.forName` 加载) |
| E4 | 超时 / 卡死的出路;求值期间停用断点 | E0 的结论 | **已做**(恢复持锁线程;**新发现**:也可能被正在加载类的停住线程挡住,那不是 Java 锁,只能报错让用户 Continue) |
| E5 | 条件 / logpoint 走 B;编译缓存 | E3 |
| E6 | 扩展侧设置(`grails.debug.evaluate.*`)、README、`CLAUDE.md` | E3 | **已做** |
| E7 | Grails 7 / 8 靶子与真实窗口验证 | E3–E6 | Grails 8 脚本驱动 20 项通过;Grails 7、真实窗口未做 |

**建议先做 E0 和 E1。** E1 不依赖任何未验证的东西,做完就能发;E0 决定第二阶段能不能按这个形状做。

---

## 7. 用户的决定(2026-10-26)

用户答「按你的建议来,先做 E0 和 E1」,即下面三条都按建议定:

1. **同意修改「读的一侧一行代码都不跑」这条架构决策**,按 §4.5 的新表述(第二阶段才生效)。
2. **Watch 在第二阶段默认执行代码**,`grails.debug.evaluate.watchRunsCode` 可关。
3. **超时默认 5 秒**,可配置。

其余标【我的决定】的,用户没有逐条看过,不同意随时改。

---

## 8. E0 spike 结果(2026-10-26)

在 `dbgtarget8` 的副本上(Grails 8.0.0,JDK 25.0.2)用独立的 JDI 客户端实测,SUSPEND_ALL 停住,所有调用 `INVOKE_SINGLE_THREADED`。
spike 代码与日志在会话 scratchpad(临时文件,不进仓库)。**只测了 Grails 8,没测 Grails 7。**

| 问题 | 结果 | 对设计的影响 |
|---|---|---|
| 停住时 `GroovyShell` / `Binding` 已加载? | 是(`classesByName` 非空);`Class.forName` 那条路没用上 | §4.2 的前提成立 |
| 目标里 `new GroovyShell(帧的 classLoader, binding).evaluate(...)` | 可行。`i * 2`、`(1..i+2).collect { it * 2 }`、`'hello'.reverse().toUpperCase()`、`self.compute(2)` 都对;`1/0` 以 `InvocationException`(内含 `ArithmeticException`)返回。帧的 classLoader 是 devtools 的 `RestartClassLoader`。基本类型放进 binding 前要先 `valueOf` 装箱 | 成立 |
| 闭包捕获的 `Reference` | **必须解包**再放进 binding:原样放时 `total + 1` 碰巧对,但 `total == 6` 为 false、`total > 5` 抛异常、GString 显示成 `Reference@…`。原样放的唯一「好处」是 `total.set(100)` 会写回帧,而赋值本来就是非目标 | §4.2 第 2 步定为:解包 |
| 应用类能按名字解析? | 能(`com.example.ExampleService`、`new …ExampleService().compute(4)`) | 成立 |
| 耗时(无缓存) | 首次 50–87 ms;同一表达式再算 26–31 ms;不同表达式 21–53 ms | 条件断点每次命中几十毫秒,§4.4 的缓存仍有必要但不急 |
| 求值时撞上断点 | 断点**会触发**(同一线程,栈深 160 对 103),**调用一直卡住直到那个事件集被恢复**(观察到 420 s 以上)。先停用全部断点请求再求值:23 ms,无事件,结果正确 | §4.3 「求值期间停用断点」**必须做**;适配器的事件循环在求值期间也不能把这类事件当成停止宣布出去 |
| 求值时加载新类 | 来了 1 个 ClassPrepare 事件;spike 的事件循环恢复了它。不恢复是否会卡住:**推断会** | 适配器现有事件循环对 ClassPrepare 是恢复的,要确认求值期间仍然如此 |
| 死锁(锁在另一个被挂起的线程手里) | 求值线程处于 MONITOR,一直卡住。**`interrupt()` 解不开**(5 s 后仍卡)。`vm.resume()` 能解开;**只恢复持锁线程**(`owningThread()` 找到)也能解开,更快更窄。`ThreadReference.stop()` 没测成 | §4.3 的超时出路改为:超时后找出求值线程在等的锁的持有者并只恢复它,找不到再 `vm.resume()`;**代价是应用不再完全停住**(被恢复的线程在跑),必须告诉用户 |
| 求值后的帧 | 旧 `StackFrame` 抛 `InvalidStackFrameException: Thread has been resumed`;重新取帧位置和局部变量都正确 | §4.2 第 6 步成立 |

**结论**:第二阶段可以按 §4.2 的形状做。要改的两处:`Reference` 解包;超时出路不是 `interrupt()`,而是恢复持锁线程(或整个 VM),并明确告诉用户应用已部分恢复运行。

