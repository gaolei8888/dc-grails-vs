# CLAUDE.md

本文件为在此仓库工作的 Claude Code 提供指引。

## 这是什么

`dc-grails-vs` —— 一个 VSCode 扩展,给 **Grails/Groovy 项目**提供命令面板集成。

- `package.json`:`name: "grails-gradle-extension"`,`publisher: "gaolei8888"`,version 0.1.31(pre-release)
- `extension.js`:1953 行 JS(2026-10-12 加兼容别名之后数),注册 **205 条命令**(逐 id 核对;`package.json` 声明 204 条):
  - 10 条显式命令 —— `grails.runApp` / `stopApp` / `debug` / `debugTests` / `stopDebug` /
    `attach` / `explainException` / `showExceptionContext` / `openApp` / `showOutput`
  - `genericCommands[]` 76 条 —— 注册成 `grails.<cmd>`(`create-*`、`generate-*`、`dbm-*`、`s2-*`……),
    走 `grailsw`
  - `gradleTasks[]` 119 条 —— 注册成 `gradle.<task>`(`bootRun`、`build`、`test`、`idea`……),
    走 `gradlew`
  - `package.json` 声明 204 条,零缺口零重复;唯一差额是 **`grails.openApp` 注册了但没声明**
    —— 它只作为 status bar 的点击目标,故意不进命令面板(2026-10-12 移除 QA 后逐 id 核对:10 + 76 + 119 = 205)
- `snippets/`:Groovy/Grails 代码片段
- **QA 子系统已移除(0.1.31)**:Run QA 面板、Playwright 浏览器用例、AI 浏览器用例、Domain/H2 规格生成、测试身份绕过都不在这个版本里(用户决定)。保留:异常解释(`lib/explain-exception.js`、`lib/exception-context.js`)与 GSP 支持。用户项目里已有的 `.grails-qa/` 目录不动。`playwright-core` 仅作 devDependency 保留,只给 `test/editor.test.js` / `scripts/test-editor.js`(`npm run test:editor`,真实 VS Code 窗口测试)用,不随 vsix 发布。
- **已经在 Marketplace 上**:**0.1.31(pre-release)已于 2026-10-12 发布**(`vsce publish` 返回 `Published`,见「开发」);此前最新是 0.1.29,0.1.30 从未发布。发布后一段时间内公共索引仍显示 0.1.29(Marketplace 审查中),随后 `vsce show` 已列出 0.1.31(pre-release,2026-10-12)—— **已确认**;**别重复发布**

**这是一个通用工具,不绑定任何具体业务项目。** 需要一个 Grails 应用做靶子时,自建空白
Grails 应用(7 或 8),不要借用别的业务仓库。**目标是同时支持 Grails 7 与 Grails 8**
(现状见下「Grails 7 / 8 支持」)。

调试靶子在**仓库外**(别放进来,会进 git 和 vsix),根目录 `~/Documents/work/dc/dc-grails-vs-target/`。
**Grails 7 与 8 两个都在这台机器上**(2026-12-23 核对),起法都是 `./gradlew bootRun --debug-jvm`(JDWP 5005,suspend=y):

- `dbgtarget` —— forge 生成的空白 Grails rest_api(原 7.2.3,2026-12-23 起 **7.2.5**,Gradle 8.14.8),加了一个类级
  `@Transactional` 的 `ExampleService`(`plainMethod` 标 `@NotTransactional`,`transactionalMethod` 方法体里含 `each` 闭包)
  和调它的 `ExampleController.index`。`GET /example` 触发。没有 `/nested`(404)。要重建:
  `curl -sL -o app.zip "https://prev.grails.org/create/rest_api/com.example.dbgtarget?javaVersion=JDK_17"`,
  再把 `gradle.properties` 的 `grailsVersion` 改成 7.2.5(2026-12-23 时 `prev` 给的是 7.1.8;`latest` 已是 8.1.1,
  对 `JDK_17` 返回 400)。
- `dbgtarget8` —— 空白 Grails rest_api(原 8.0.0,2026-12-23 起 **8.1.1**,Gradle 9.9.4),形状同 `dbgtarget`,另加 service 方法
  `nestedMethod`(嵌套闭包)、controller action `nested()`、`/nested` 的 URL mapping,以及 `ApplicationController.index` 里的
  `int a = 300`。`GET /example`、`GET /nested` 触发。要重建:
  `curl -sL -o app.zip "https://latest.grails.org/create/rest_api/com.example.dbgtarget?javaVersion=JDK_21"`
  —— zip 解出来的目录叫 `dbgtarget`,要改名成 `dbgtarget8`;`latest` 给的版本会往前走。

`javaVersion` 要写 `JDK_17` / `JDK_21`,不是 `17` / `21`;forge 已迁到 Apache,`start.grails.org` 只剩跳转页。重建只得到空白骨架,
上面的 service / controller 要自己补。

**历史:另一台开发机上的副本(2026-10-25)**。那台机器上该目录原本不存在,只重建了一个 `dbgtarget8`(Grails 8.0.0、Gradle 9.8.0),
按旧描述**重写**:`ExampleService` 是 `compute` 与 `nestedMethod`,`GET /example` 返回 `{"result":6}`,`GET /nested` 返回
`{"result":10}`(已启动实测,200),没有补 `int a = 300`。所以下文 2026-10-25 – 2026-11-08 的记录(E7、MCP、`mcptarget`)用的是那一份:
行号、闭包编号、命中次数都与「Grails 7 / 8 支持」里的不同,不能直接对比。当时那里没有 Grails 7 靶子,`latest` 对
`javaVersion=JDK_17` 也返回 Grails 8.0.0(2026-10-25 实测),`prev.grails.org` 是后来才用上的。在那份上还实测过:`components`、
`dependentComponents`、`model`、`dependencyManagement` 四个任务报 `Selection failed`,`help` 正常。

## 当前状态(2026-09-06)

**2026-10-12 的版本线**:本分支(`merge-dev`)把 origin/dev(0.1.14 – 0.1.30:条件 / logpoint / 数据断点、GSP、QA(后已移除)、异常解释)与本地 0.1.31 线(Grails 7/8、launch 配置、JDK 发现、`groovy-dap` 改名……)合在一起,见下「合并 origin/dev(2026-10-12)」。下面这一节是 origin/dev 写的,版本号按它当时的情况。

**Groovy 调试适配器已经做出来并发布**,最新已提交 Marketplace 的版本是 `0.1.19`(pre-release,
publisher `gaolei8888`)。主线任务从「让断点能绑上」变成「继续把这个调试器做好用」。

**`0.1.19` 已于 2026-09-06 按用户授权发布，vsce 返回 Published；已通过本地VSIX安装到日常编辑器，CLI确认版本0.1.19；当前窗口需Reload Window加载。** 0.1.18 补真实编辑器回归、GSP 高亮和 AI 解释异常；0.1.19 加 Grails QA 引擎、UI 和认证选项(QA 已在 0.1.31 移除,见上)。
发布后立即查询公共版本索引仍为0.1.17，正在等待Marketplace索引/校验传播；不要因暂未显示而重复发布同一版本。
最新验证与实现见设计文档 §7.14、`docs/testing.md`。开头的 0.0.1/394 行是历史背景。

### Grails QA(0.1.19 – 0.1.30)已在 0.1.31 移除

0.1.19 – 0.1.30 期间做过 Run QA 面板(`qa/`、`lib/qa-panel.js`、`media/qa.*`)、Playwright 浏览器用例、
AI 浏览器用例、Domain/H2 规格和测试身份绕过。用户决定整体移除;细节只留在 git 历史和 `CHANGELOG.md` 里
0.1.19 – 0.1.30 的条目,这里不再展开。已发布的 0.1.19 – 0.1.29 里仍带着它。

### 设计文档(权威,先读它)

```
docs/2026-08-29-vscode-groovy-debug-adapter.md
```

根因分析、算法、每一次实测的数据都在里面。**§7.x 是按时间排的实测记录**,改任何东西之前
先看对应那一节 —— 里面记着好几个我自己踩过两次的坑。

### 一句话背景

VSCode 里 `.groovy` 断点永远是空心的 —— `vscode-java-debug` 把「文件 URI → 全限定类名」
写死在 JDT 上,而 JDT 不索引 `.groovy`。没有任何配置能改。所以自己写了一个 debug adapter
(类型 `groovy-dap`;`grails.debug.adapter: "java"` 才走旧的 vscode-java-debug 路,并继承这个限制)。

### 核心思路

attach 模式下不需要解析 Groovy:`ReferenceType.locationsOfLine(n)` 就是「这个类是否拥有
该行」的权威答案,闭包合成类的 `sourceName()` 与外层同名 —— 所以闭包问题自动消解。详见 §4。

### 已经做出来的(括号是发布的版本)

| 功能 | 版本 | 验证程度 |
|---|---|---|
| `.groovy` 断点、闭包、签名行下滑、命中去重 | 0.1.0 | harness + 编辑器 |
| 199 条命令走对 wrapper(带连字符的走 `grailsw`) | 0.1.0 | 真实项目实测 |
| 异常断点、Debug Tests、GORM trait 字段过滤 | 0.1.2 | harness |
| devtools 重启后丢弃陈旧请求 | 0.1.6 | harness |
| Grails scope(`params`/`request`/`response`/`session`)、map 展开 | 0.1.7 | harness |
| hover / watch(只读路径求值) | 0.1.8 | harness |
| step over 改用断点拼,不走 JDI stepping | 0.1.9 | harness |
| logpoint、命中次数 | 0.1.10 | harness |
| step into 进 `@Transactional`;**行断点全装 location** | 0.1.11 | harness |
| 条件断点(**只做比较**) | 0.1.11 | harness |
| **表达式求值第一阶段(E1)**:Watch / Debug Console / hover / 条件 / logpoint 支持运算、`&& \|\| !`、三元 / Elvis / `?.`、`size()` / `length()` / `isEmpty()`(读字段,不执行代码) | 0.1.32 | `verifyProtocol`(假帧 + 纯 Java e2e);真实窗口(2026-11-08,8.0.0;2026-12-23,7.2.5 / 8.1.1) |
| setVariable | 0.1.12 | harness |
| step assist 按线程分开 | 0.1.13 | harness |
| **`.gsp` 断点** | 0.1.14 | harness |
| GSP 单步;**stepIn 的多包过滤器缺陷**;Marketplace 图标 | 0.1.15 | harness |
| war 里的 GSP 断点(按路径尾部匹配) | 0.1.16 | harness |
| **数据断点**;Attach to Running App | 0.1.17 / 0.1.18 修复 | harness + 真实编辑器 |
| **GSP 高亮** | 0.1.18 本地 | TextMate 测试 + 编辑器截图 |
| **AI 解释异常 / 查看异常上下文** | 0.1.18 本地 | 真实异常/无模型流程 + 模拟 provider；在线生成未验 |
| Grails 8 支持、launch 配置 `Grails: Debug App`、JDK 自动发现、status bar 只在 Grails 工作区显示 | 0.1.31 | 脚本驱动 + 真实窗口(见「Grails 7 / 8 支持」「已修(2026-10-11)」) |
| 调试类型改名 `groovy-dap`(**破坏性**:新配置写 `"type": "groovy-dap"`;旧 `"type": "groovy"` 在没有别的扩展占着 `groovy` 时靠兼容别名继续可用,装了 Code Groovy 的机器上仍必须改) | 0.1.31 | 真实窗口(扩展能激活);合并时 `lib/explain-exception.js` 的 tracker 也跟着改 |
| `continued` 事件先于 resume(其它线程不再卡在 PAUSED)、冷 JVM 下 stepIn 的 juli 排除、逐变量读局部变量 | 0.1.31 | `verifyProtocol` + 真实窗口(`continued`);juli:7 / 8 冷热 trace(合并前) |

表里只写 harness 的断点、单步、异常断点、GSP、条件、logpoint、`setVariable`,2026-12-23 又在真实窗口里用 0.1.32 验过(war 里的 GSP 除外),
哪些是真实按键、哪些经 DAP 请求,见「0.1.32 在 7.2.5 / 8.1.1 上的复验」。

### 最容易再踩一次的几个坑

1. **JDI 一个请求上的多个 class filter 是「与」不是「或」**(§7.11)。要表达「或」就建多个
   请求。这条曾让 stepIn 在任何有两个顶层包的项目里静默失效,而且是「单包靶子恰好掩盖了它」。
2. **Groovy 一行编译两份、共用同一行号,跑的往往是第二份**(§7.2 ③)。断点必须**全装**,
   去重放在命中侧。这条 §7.2 明明记过,我在 step assist 里又踩了一次(§7.6)。
3. **`invokeMethod` 会让线程先跑起来,之前拿到的 `StackFrame` 全部作废**(§7.8)。
   顺序必须是「先造值,再重新取帧,最后写」。
4. **GSP 没有 SMAP**,行号映射在 `GroovyPageMetaInfo.lineNumbers`(`int[]`,**0 基**:
   `lineNumbers[G-1]` 是生成行 G 的页面行);类名就是页面的绝对路径,部署后会变(§7.9–§7.12)。
5. **一次只跑一个 harness case** —— `runcase.sh` 收尾会杀掉所有 `dapspike` 进程。

### Grails 7 / 8 支持(2026-10-11 脚本驱动实测;主要流程另在真实 VSCode 窗口里抽查过,见本节末尾)

这些改动的提交历史:`git log 37b3c5d^..2cb7cee`。

**注意**:本节的实测数据都是在并入 origin/dev **之前**、用本地 adapter(step over / step into 走 JDI stepping)做的。并入之后 step over / step into 改成 origin/dev 的「断点拼出来」的做法,合并后的重跑与差异见下「合并 origin/dev(2026-10-12)」。

| | Grails 7 | Grails 8 |
|---|---|---|
| 实测版本 | 7.2.3(Groovy 4.0.33) | 8.0.0 GA(2026-10-04 发布;Groovy 5.1.3、Gradle 9.8.0、Spring Boot 4.1.1) |
| 应用所需 Java | 17+ | **21 起**(最低) |
| 靶子 | `dbgtarget` | `dbgtarget8` |

**extension 本身不需要为 8 改任何代码。** adapter(`server/`,Java 17 构建)跑在 JDK 21 上没问题;
要注意的只是 **Grails 8 的应用必须用 Java 21 起**。

8 上已验(与 7 上一致):

- `bootRun --debug-jvm` 仍打印 `Listening for transport dt_socket at address: <port>`,端口解析照旧。
- `grailsw` 仍会生成,`grailsw create-controller` 可用;`genericCommands[]` 的 76 条与 7 完全一致
  (`grailsw help`:7 上 37 条、8 上 38 条,多出 `config-report`)。
- T0 验收 1–5、`Reference` 解包、签名行下滑、命中去重(8 上每个请求停 8 次;7 上记录的是 4 次,
  两个靶子形状不同,**未**核对是否可直接比)、`next` 单步,全部通过(Grails 8 / Groovy 5.1.3)。
- 「step over 回 controller 后跳过剩余代码」那条缺陷**再次未复现**(见 T1 余项第 2 条)。

8 上的差异(**外观,非失败**):

- 闭包合成类编号会变(`_closure2` → `_closure3`)—— 算法不认类名,不受影响。
- `@Transactional` 回调帧在调用栈里显示 **行 0**。推测纯外观,**未验证**。
- Grails 8 / Gradle 9 删掉了 4 个内置 help 任务:`components`、`dependentComponents`、`model`、
  `dependencyManagement`。它们**仍在 `gradleTasks[]` 里**(已知,尚未移除)。

`stepIn` / `stepOut` / step filter 实测(**并入前的本地 adapter**,下列 `@Transactional` 不进入、i=1,2,3、行中段等结论已被合并后的行为取代,
已接受的差异见「合并 origin/dev(2026-10-12)」;脚本驱动 DAP 客户端,JDK 21.0.10,2026-10-11;
Grails 7.2.3 与 8.0.0 在每个用例里的 file:line 序列**完全一致**,只有 bci 差约 3–5):

- `stepIn` 从 controller 进 `@NotTransactional` / 普通 service 方法:落在 service 源码(svc:16),7、8 相同。
- `stepIn` 到 `@Transactional` 调用上**不进入**(已知限制,**已确认**,7、8 相同):调用返回后在
  同一行再停一次,然后继续。
- `stepIn` 在 `.each` 行进入闭包体(`…doCall:23`,i=1,2,3)以及嵌套闭包(closure4:31、closure5:32),
  结果正确 —— 冷 JVM(全新 JVM 的第一个请求)与热 JVM 都对;冷 JVM 曾跳过闭包,已修,见「已修(2026-10-11)」。
- `stepOut` 在 7、8 上都可用(**已验**,此前只经过编译):闭包 → 外层方法行(行中段,`each` 返回之后;
  剩余迭代会跑完、不停);嵌套闭包 → 外层方法 → controller;service 方法 → controller 行。
- `next` ×5 / ×10 没有重复停。`stepIn` 会在同一行、不同 bci 上**连续重复停**(行中段再停;
  一次运行 3 次,×16 的一次运行 4 次);没有 line+bci+depth+locals 全相同的重复。
- step filter:`java.*`、`jdk.*`、`groovy.*`、`org.codehaus.*`、`org.springframework.*`、核心
  `org.grails.*` 里**没有**任何 stop / step 事件(JDI 层 exclude 生效)。排除表之外的帧
  (`org.jboss.logging` 152 个事件,是一次完整 driver 运行(9–11 个场景)的**总数**,不是每个请求;
  `io.micrometer` 7 上 35、8 上 216,原因未知,**且两边不是同口径**:7 那次 `/nested` 返回 404,
  只步进了 9 个场景;8 那次跑满 11 个,是在同一个 JVM 上的第二遍 —— 对比被混淆了)
  会被步进经过、再由 `isOutsideProject` 跳过 —— 代价是多几次往返,不影响正确性。

**还没验证的**(别当成已支持):

1. **VSCode UI**:用户 2026-10-11 在**真实窗口**里见过:status bar 的 Grails / Debug / Stop 按钮、
   经命令 / status bar 启动 Debug、断点命中且为实心、Locals / Watch 的值、Watch 里求变量路径、
   改值(「改值可以了」;发的是 `setVariable` 还是 `setExpression` 不知道;那是合并前的本地实现,合并后 `setExpression` 已不再广告)、类重载后断点重新绑定。
   **另一个 Claude 会话(dc-octo)2026-10-12 驱动用户的真实 VSCode**(装的是 HEAD 8c8e753 构建的 vsix,
   靶子 `dbgtarget8` = Grails 8.0.0,JDK 21.0.10,有截图,用户要求的测试)又验了:launch 路径、JDK 发现
   (`env -i` 启动)、双启动保护、工具栏单步,见「已修(2026-10-11)」第 8、9 条与下面的「真实窗口单步」。
   同日又用 dc-octo(dco)在装了「工作区当前树」构建的 vsix 的真实窗口里验了第 11、12 条的两个修复(见「已修
   (2026-10-11)」)。
   F5、F10/F11 按键当时没验(测试者按不了),**2026-12-23 已验**(见「0.1.32 在 7.2.5 / 8.1.1 上的复验」);hover 2026-11-08 在 8.0.0 上验过。
   **仍未验**:Windows / Linux 路径;暂停时点 Stop(已知限制,见「未修」);单步之后再 Continue 的路径。
2. Micronaut 变体(文档说要 JDK 25)。
3. 依赖插件的命令:`dbm-*`、`s2-*`、`asset*`。

副作用:`grailsw` 会把各版本的 CLI 缓存到 `~/.grails/wrapper/`。

### 升级到 Grails 7.2.5 / 8.1.1(2026-12-23,脚本驱动)

上面各节的 7.2.3 / 8.0.0 数据是历史记录,保持原样。本节升级前后的对比用的是 `2298b8a` 的代码,即 **0.1.31**(还没有合并 0.1.32)。

| | 7.x | 8.x |
|---|---|---|
| 最新稳定版(发布日) | 7.2.5(2026-12-09) | 8.1.1(2026-12-17;8.0.x 线是 8.0.2,同日) |
| Groovy / Gradle / Spring Boot | 4.0.33 / 8.14.8 / 3.5.16 | 5.1.4 / 9.9.4 / 4.1.3 |
| 应用所需 Java | 17+ | 21+ |
| 支持截止(该 tag 的 `grailsEndOfSupport`) | **2026-12-31** | 2027-07-31 |

9.x 只有里程碑 9.0.0-M1(2026-12-09,Groovy 6.0.1、Spring Boot 4.2.0),没有 GA,未测。

- **扩展代码与 adapter 没有改动**,没有东西坏。靶子各只改了 `gradle.properties` 的 `grailsVersion` 和 Gradle wrapper
  (jar + properties)。
- **已验**(JDK 21.0.10,HTTP 用 18080):`Listening for transport dt_socket` 行照旧;重写的 S1–S10 harness 在升级前后
  各跑一遍(每个场景冷启动,S3 / S6 加热的第二遍),断点绑定(含 bci)、停顿的 file:line、局部变量**逐行相同**,也与
  「合并 origin/dev(2026-10-12)」的记录一致:方法返回后停第 10 行、`stepIn` 进 `@Transactional`、`.each` 只停第一次
  迭代、`stepOut` 23→22→10 与 32→31→30→16。原 harness 没留下来,场景是按记录重写的,**未必与当年逐条相同**。
- `grailsw help` 37 / 38 条、`gradlew tasks --all` 的任务名,升级前后相同;`grailsw create-controller` 两边可用。
  那 4 个 help 任务在 7.x 上仍在,所以 `gradleTasks[]` 不动。
- 8.1 新骨架默认开 `org.gradle.configuration-cache=true`:8.1.1 上带 `--configuration-cache` 跑 S1、S2,结果相同。
- **GSP 行号表:上游缺陷,8.1.1 已修**(grails-core #17180,release notes 从 8.0.2 起列出)。同一个临时页面(两行
  `<%-- --%>` 注释 + 多行 `<% %>`),断点设在 4、7、9、10、13、15、16、17:7.2.3 / 7.2.5 / 8.0.0 停 `4 17 10 15 16`(漏停且行号错),
  8.1.1 停 `4 7 9 10 13 13 15 16 17`(全对)。没有注释 / 多行 scriptlet 的页面在 7.2.5 上正确。`lineNumbers` 仍是 0 基 `int[]`。
- **坑:`grailsw` 的 `build/.dependencies` 缓存只跟 `build.gradle` 比时间戳**。只改 `gradle.properties` 的 `grailsVersion`
  时它继续用旧版 profile;Gradle 缓存清掉旧 jar 之后报 `No profile found for name [rest-api]`。删掉这个文件即可。
- **这一轮没验**:真实 VSCode 窗口、`pnpm test:editor`、数据断点、异常断点、GSP 单步 —— 同日在 0.1.32 的代码上补验了,见下一节;
  8.0.2、Micronaut 变体、`dbm-*` / `s2-*` / `asset*`、Windows / Linux 仍没验。

### 0.1.32 在 7.2.5 / 8.1.1 上的复验(2026-12-23,真实窗口 + 脚本驱动)

代码是 `1b3bf67`(**0.1.32**);隔离的 VS Code 1.151.1,JDK 21.0.10,macOS。除非注明,7.2.5 与 8.1.1 结果相同。

- **自动检查**:`verifyProtocol` 76 过 / 0 失败,`pnpm test` 37 / 37,lint 0 error / 12 warning。
- **`pnpm test:editor`**:两个版本都 4 / 4。默认靶子 `../grails-dap-testbed/dapspike` 本机不存在,用的是两个靶子的副本加上 fixture。
  7.2.5 第一次是 3 / 4:macOS 上变量面板的右键菜单是**系统原生**的,Playwright 看不见;在隔离 profile 里设
  `"window.menuStyle": "custom"` 之后通过。**`scripts/test-editor.js` 还没有这个设置**(未修)。
- **真实窗口、真实按键 / 点击**:F5 启动、Shift+F5 停止、status bar 的 Debug / Stop、断点与局部变量、F10、F11(进 `@Transactional`
  与闭包)、Shift+F11、Caught Exceptions 勾选框与异常弹窗、GSP 断点、GSP 正文里 F10 与 Shift+F11 出去、变量面板菜单的数据断点(写)。
- **真实窗口里,但经 DAP 请求或断点 API(不是手点)**:数据断点(读 / 写)、`evaluate`、条件、logpoint、`setVariable`。
- **只用脚本驱动的客户端**:S1–S10 单步与上一节(0.1.31 的代码)相同(S6 / S7 只在 8.1.1 上);taglib 里的断点,以及从 taglib
  step out 回到页面。
- **GSP 行号**:带注释与 scriptlet 的页面在 7.2.5 上漏停(上游 #17180),8.1.1 全对,与上一节一致。
- **发现三个缺陷**:Step Into 那条同日已修(未发布),另外两条没修,见「未修」开头几条。两个 Grails 版本上一样,所以不是升级带来的;多半早于 0.1.32,但**没有在旧版本上测过**。
- **是行为,不是缺陷**:只开 Uncaught 时,action 抛异常返回 500 也不停,因为 Grails 自己捕获了它;在 JDK / Groovy 运行时内部抛出的异常,
  停在 controller 那一行,不是 service 那一行。
- **没验**:UI 里的鼠标悬停、在 Debug Console / Watch 里打字、双击改值(前两项 2026-11-08 在 8.0.0 上验过)、这两个版本上的 MCP 入口、
  AI 在线生成、war 里的 GSP、8.0.2、Micronaut、`dbm-*` / `s2-*` / `asset*`、Windows / Linux。

### 还没做 / 已知限制

- **本轮已补编辑器 UI 回归**：Attach 输入框、GSP gutter 断点/单步、变量面板右键数据断点、
  真实异常上下文与无模型流程。其余功能不因此视为全部完成 UI 回归。
- **Linux 的进程管理分支从没执行过**(`lsof` / `ps` / `SIGKILL`)。macOS 上 Stop 已在真实窗口验过(2026-10-12、2026-12-23),
  但 `SIGKILL` 兜底有没有走到没核。
- **表达式求值**:设计见 `docs/2026-10-26-expression-evaluation-design.md`。**第一阶段(E1)已做**:
  `jdi/Expression.java`,在适配器这一侧读帧求值,不在目标里执行任何代码(见「已修(2026-10-26)」第 4 条)。
  **第二阶段的 E3 / E4 / E6 已做**(`jdi/TargetEvaluator.java`,见「已修(2026-10-26)」第 5、6 条);E7 在 Grails 8 上脚本驱动验过,真实窗口 2026-11-08 验过(8.0.0);E5(条件 / logpoint 执行代码)未做。
- **预编译 GSP 不存在**:Grails 7.2.3 没有 `compileGsp` 任务,war 里是页面源码(§7.11)。
- **Watch 里改值(`setExpression`)延后**:合并 origin/dev 时有意没有带入本地的实现(能力不广告);Variables 面板的 `setVariable` 可用。
- **AI 在线生成尚未实测**：本轮隔离 VS Code 没有可用模型/账号，不能将模拟 provider 算成在线验证。

### AI 功能状态

owner 问过。结论是**不要再做一个聊天框**(那是 Copilot 的活),值得做的是把调试器手里的
活数据当上下文:

1. **解释异常** —— 异常断点命中时,把异常类型、message、过滤掉框架帧之后的栈、相关源码行
   一起给模型。**已实现**，只由用户命令触发；模型选择后才发送，上下文可先本地查看。
2. **解释这次停顿** —— 当前帧 + 局部变量 + Grails scope。
3. **自然语言 → 断点条件 / logpoint**,并且能当场用现有的比较式校验。

`engines.vscode` 已提高到 `^1.90`。使用 `vscode.lm.selectChatModels({})`，不绑定 Copilot
或特定模型。没有 provider 时打开本地上下文并提示配置；授权由 VS Code 处理。
最多 12 个工作区栈帧、3 个文件附近源码，不采集局部变量/request/session，不自动发请求。
继续/单步/结束调试会取消请求；读取期间 stop 变化会丢弃旧上下文。

### T1 进行中:`server/` 已建并跑通(2026-08-30)

`server/` = Java 17、**零第三方依赖**、产物 `dist/groovy-dap.jar` 101334 字节(2026-10-12 并入 origin/dev 之后重测;合并前是 76649)。20 个 DAP 命令
(19 个各有 handler,`disconnect` / `terminate` 共用一支;含 `evaluate`、`setVariable`;**不含** `setExpression`:Watch 里改值延后)和 6 类事件已实现;断点绑定、签名行下滑、闭包补装、命中去重、`Reference` 解包、栈帧回映射
都在空白 Grails 7.2.3 应用上用脚本驱动的 DAP 客户端验过。详见文档 **§7.3**。

**T1 余项**(文档 §7.3 有完整列表与实测数据):

1. ~~编辑器里一次都没跑过~~ —— **已在 Extension Development Host 实跑通过**(2026-08-30,
   见文档 §7.4):断点能下并转实心、闭包类加载后自动补装、变量面板正确、单请求总停顿 4 次
   (去重生效)、多线程并发命中互不干扰。JVM 是 JDK 25。那一轮暴露并修掉了 4 个 harness
   不可能发现的缺陷(裸 `gradlew.bat`、变量面板静态字段、toolchain、Stop 不杀应用 JVM)。
   F10/F11 按键 2026-12-23 已在真实窗口验过(0.1.32,7.2.5 / 8.1.1)。
2. **无法复现,成因不明**:「从 service 方法末行 step over 回到 controller 后再按一次会跳过
   剩余代码」这条,2026-08-31/09-01 用 9 种靶子形状(6 个合成 + 3 个真实 Grails 7.2.3)、
   两个 adapter 版本(HEAD 与记录该缺陷的 `15bf219`)、JDK 21 与 25 全部跑过 —— **每次都正确**。
   连带证伪了原先的成因结论(「行中段的 bci」),也排除了 Groovy indy callsite、反射/native
   调用方、深栈、无行号中间帧、restep 链本身、「那两行不在该方法里」。
   见 `docs/experiments/2026-08-31-step-over-midline/`(harness + 逐组数据)与文档 §7.3。
   (这些实验针对的是并入前的 JDI step over;并入 origin/dev 之后 step over 不再走 JDI stepping,见文档 §7.3「已修(2026-09-04)」。)
   再遇到时必须留 `trace: true` 的完整 step 序列 + `javap -c -l` 的 LineNumberTable。
3. **已知限制**:~~`stepIn` 步不进 `@Transactional` 方法~~(2026-10-11 在 7 / 8 上确认,那是并入前的本地 adapter;并入 origin/dev 之后 S2 在 7.2.3 与 8.0.0 上**能进入**,见「合并 origin/dev(2026-10-12)」);
   ~~`stepOut` 只经过编译没实测~~ —— 已验(2026-10-11,7 / 8,见「Grails 7 / 8 支持」);
   多线程同时命中的行为未验。冷 JVM 下 `stepIn` 跳过闭包、变量面板
   `InconsistentDebugInfoException` 两条已修(2026-10-11),见「已修(2026-10-11)」。
4. 只读变量求值**已做**(见「已修(2026-10-11)」第 3 条;合并后是 origin/dev 的实现);条件断点(只做比较)、logpoint 来自 origin/dev;一般表达式求值、
   非字面量赋值、改对象 / 集合、**Watch 里改值(`setExpression`,合并时有意延后)**仍属 T2;`setVariable`(只改字面量)已做,
   见「已修(2026-10-11)」第 7 条。

### 已定的架构决策

- **不新建仓库**,就在 `dc-grails-vs` 里做;**不改名**(理由见文档 §6.1)
- DAP server **必须跑在 JVM 上**(JDI 是 Java API),extension 侧用
  `DebugAdapterExecutable('java', ['-jar', ...])` 拉起
- **server 用 Java 写**,不用 Kotlin/Groovy —— 决定性理由是自举陷阱:用 Groovy 写的调试器
  自己没法调。其余理由(启动延迟、vsix 体积、JDI 是 Java API)见文档 §10
- 目标结构:`extension.js`(Grails 专属)+ `server/`(面向通用 Groovy,对 Grails 零依赖,
  将来可零重构抽走)→ `dist/groovy-dap.jar` 打进 vsix
- **读的那一侧一行代码都不跑**(hover / 变量面板 / 数据断点;条件与 logpoint 目前也只读)。
  **2026-10-26 用户同意改写这条决策**(设计稿 §4.5、§7):**用户主动输入的表达式**(Debug Console;Watch 默认也算,
  attach 参数 `evaluateWatchRunsCode: false` 可关)在第一阶段读不出来时,可以在目标里执行,且只经由
  `TargetEvaluator`(目标自己的 `GroovyShell`)这一条路径。hover 永远不执行。setVariable 造装箱值的 `valueOf` 例外照旧
  (只限 8 个 JDK 装箱类,`INVOKE_SINGLE_THREADED`,理由与边界见设计文档 §7.8,`WriteChecks` 钉住);第二阶段的执行由 `GroovyEndToEndChecks` 覆盖。
- 编译与运行都需要 `--add-modules jdk.jdi`(该模块不在默认根模块集合中)
- **发布到 Marketplace** —— vsix 体积是真实约束。2026-10-12 移除 QA 之后实测(`vsce package --no-dependencies --pre-release`):
  vsix 155,076 字节、15 个文件(移除前、并入 origin/dev 之后是 3,381,267 字节、147 个文件,大头是 `dist/qa-browser` 里的 Playwright driver);
  最大的是 `dist/groovy-dap.jar`(101334 字节)与 `extension.js`(70625 字节)。包里没有 `qa/`、`media/qa*`、`node_modules`、`docs`、`server`、`scripts`、`CLAUDE.md`。`.vscodeignore` 另加了 `dist/qa-browser/**`,防止旧构建残留随包。`publisher` 已是合法 id `gaolei8888`
- **Watch 里改值(`setExpression`)延后**:合并时有意不带入,`supportsSetExpression` 不广告


### 合并 origin/dev(2026-10-12)

在隔离 worktree(`~/Documents/work/dc/dc-grails-vs-merge`,分支 `merge-dev`,从本地 `main` 3ce317e 拉出)里 `git merge --no-commit --no-ff origin/dev`(cecc37d),**未提交**。7 个冲突文件手工解决,其余两边的文件都带上。

- **evaluate / 改值取 origin/dev**:`PathEvaluator`、`MapReader`、`Values`、`ValueFactory`、`Variables.Node.set`、`onEvaluate` / `onSetVariable`。本地的 `PathExpression` / `ValueParser` / `EvaluationException` 删除(合并后没有任何东西用它们);**`setExpression`(Watch 里改值)延后**,`supportsSetExpression` 不广告。origin/dev 造装箱值时在目标里调 `valueOf` 被接受,**新增测试把它钉住**(`WriteChecks`:只允许 8 个 JDK 装箱类的 `valueOf`、一个基本类型参数、`INVOKE_SINGLE_THREADED`)。
- **调试类型统一 `groovy-dap`**:`package.json`(debuggers、activationEvents、breakpoints / languages 保留 origin/dev 的 `gsp`)、`extension.js`(含 origin/dev 的 `grails.attach`,它原来写死 `'groovy'`)、`lib/explain-exception.js`(tracker 工厂原来注册在 `'groovy'` 上,不改的话异常解释会悄悄失效)、测试。`grails.debug.adapter` 的取值不变。`grails.attach` 现在也会在同一 host:port 上已有 `groovy-dap` 会话时警告并不再附加一次。
- **从本地移植到 origin/dev 的 server 上**(各有测试):`org.apache.juli.*` 加进 `DEFAULT_STEP_EXCLUDES`;`continued{allThreadsContinued}` 在响应之后、**resume 之前**发,`onContinue` 与 `onStep` 都发(原来 `onContinue` 是 resume 之后);局部变量逐个 `frame.getValue`、只跳过 `InconsistentDebugInfoException`;求值遇到这个异常报 `'<name>' is not readable at this point ...`(origin/dev 的 `resolveRoot` 原来吞掉它并误报「no local, field or request attribute named」);`PathEvaluator.rejectUnsupported` 与括号匹配识别引号(`params['user-id']`、`map['a/b']`、`headers['x?y']`);`DapChannel` 接缝、`LoopbackChannel`、整个 `server/src/test`、`verifyProtocol` JavaExec、`scripts/build-server.js` 的错误报告。
- **测试数**:合并前本地 `verifyProtocol` 有 46 个块、45 项通过;合并后 45 个块、**44 项通过 / 0 失败**。删掉或改写的本地检查:`PathExpression` 文法表(被「调用 / 运算符 / 闭包按名字拒绝」+「引号内字符不算运算符」取代);200 元素上限的求值检查(origin/dev 的求值没有这个上限);「过期帧是错误不是异常」(单元层;e2e 里仍有 stale frame 检查);`ValueParser` 的 100 多行字面量表(十六进制、`L` 后缀、转义、范围措辞……origin/dev 的 `ValueFactory` 没有这些,换成 32 行 `ValueFactory` 表);「装箱 `Integer` 被拒」「`Reference` 被拒」两条拒绝检查(origin/dev 允许,改成正向检查);合成名 / `final` 字段 / 被截断元素的拒绝(origin/dev 的代码里没有这些,`final` 由 JVM 拒绝,e2e 里验过);`setExpression` 检查(延后);JDI `InvalidTypeException` / `ClassNotLoadedException` 的专门措辞(origin/dev 统一报 `could not set ...: <异常>`)。新增:引号内运算符字符、不可读局部变量的求值消息、`valueOf` 钉住、`continued` 覆盖 `stepIn`、条件 / hit count / logpoint 的 e2e。
- **合并后的脚本驱动复验**(2026-10-12,JDK 21.0.10,jar 101334 字节;scratchpad 里的 S1–S10 harness,`sourcePaths` 取扩展 `defaultSourcePaths` 的 artefact 目录;每个场景冷启动一次 `bootRun --debug-jvm`,S3、S6 另有热的第二遍):**两个靶子的 file:line 序列相同**(`dbgtarget` 7.2.3 与 `dbgtarget8` 8.0.0;除闭包编号 `closure2` 对 `closure3`;7 上的 `/nested` 返回 404,S6 / S7 不适用)。与合并前记录(本地 adapter)比:S4、S5a、S5b、S9 相同(8 上 S7 也相同),**其余不同,且是 origin/dev 的 step over / step into 设计带来的**:S1 方法返回后停在调用方**下一行**(10),不是调用行中段(9);S2 `stepIn` **能进入** `@Transactional` 方法(`$tt__transactionalMethod` 21、22、`closure:23`、25),此前是已知限制;S3 / S6 `stepIn` 进 `.each` 闭包停在 `closure:23`(冷、热一致),但**只停第一次迭代**(i=1),此前 i=1,2,3 都停;S10 同 S1。S3 一个请求含断点共停 5 次(合并前记录是 7 次)。**用户已于 2026-10-12 明确接受这一 stepIn 行为变化。**冷 JVM 下 stepIn 仍进闭包(`closure3.doCall:23`)。stepIn 要求 `sourcePaths` 是扩展传的源码目录。**注意**:harness 若把应用根目录当作唯一的 `sourcePaths`,origin/dev 的 step into 什么调用都不进(包过滤器是按 `sourcePaths` 下的目录名建的);扩展本身传的是 artefact 目录,不受影响。
- **没验证**:真实 VSCode 窗口(合并后的 evaluate / 改值 / 条件 / logpoint / 数据断点 / GSP / 异常解释 / 状态栏 / launch 配置);F5、F10/F11、hover;Windows / Linux。GSP、数据断点没有任何 server 侧测试覆盖到合并后的行为(node 单元测试 23 项,2026-10-12 加兼容别名后实跑全部通过:异常解释 + GSP 语法 + 兼容别名 8 项;GSP 5 项要 `VSCODE_BUILTIN_EXTENSIONS`)。
  **更新(2026-12-23)**:除 hover 与 Windows / Linux 外,这些已在真实窗口里用 0.1.32 验过,见「0.1.32 在 7.2.5 / 8.1.1 上的复验」;
  异常解释只到上下文与无模型流程。

## 已知缺陷

### 已做(2026-10-31):调试器的 MCP 入口(T3.1 / T3.2)

`java --add-modules jdk.jdi -jar dist/groovy-dap.jar --mcp [--allow-port N]... [--allow-run-code] [--workspace DIR]` ——
给编程智能体用的 MCP(stdio)服务,11 个工具,进程内驱动**不改动的** `DebugSession`。实现、与设计稿的差异、验证见
`docs/2026-10-11-ai-facing-mcp-design.md` §11(用户定下:先做独立 MCP,不做 VS Code 注册)。要点:`attach` 的 `resume: false`
把应用挂在启动处,下完断点 `continue` 才放行;`evaluate` 默认只读(按 hover 走),`--allow-run-code` 才在应用里执行;只连本机、
端口白名单、HTTP 只发本机。`verifyProtocol` 72 项(含 `McpChecks` 5 项);打包 jar 经真实 stdio 驱动 `dbgtarget8` 两种模式各
15 项全过。jar 170 KB。**未做**(T3.3):脱敏、看门狗、只挂起命中线程;(T3.5)扩展里的「复制 MCP 配置命令」。
README 有「For coding agents (MCP)」一节。

**接入测试(2026-11-01)**:靶子副本 `~/Documents/work/dc/dc-grails-vs-target/mcptarget`(`dbgtarget8` 加一个埋好的定价 bug:
BootStrap `loadDiscounts(GOLD: '0.20')` 存的是 String 键,`PricingService.priceFor` 用枚举 `Tier.GOLD` 查,`?: 0` 把折扣吞成 0;
`GET /price?customer=vip-ann&amount=100` 返回 100 而不是 80)。在该目录 `claude mcp add --scope project groovy-debug -- java ... --mcp
--workspace <dir>` 写了 `.mcp.json`;用 `claude -p --mcp-config .mcp.json --strict-mcp-config`(只给 MCP、`./gradlew`、读文件,禁 Edit/Write)
起一个不知道答案的 agent。**第一次**(提交 ce2d03d 的 jar):根因找对,34 轮、69 s、$0.44,但绕了路 —— `BigDecimal` / 枚举只显示
`(id=…)`、map 条目看不出键的类型(靠猜 `this.discounts.head.key`)、`discounts[tier]` 只报 "cannot index"。**修了这三条**(见下)后
**第二次**:25 轮、$0.41,`variables` 里 `keyType: java.lang.String` 加 `evaluate discounts[tier]` → `null` 直接给出答案,没有绕路。
两次都由 agent 自己起 `bootRun --debug-jvm`、`attach(resume:false)` 停住启动代码、`trigger_http` + `wait_for_stop`、`detach`。
**它报的剩余摩擦**:~~启动期的停住被误当成请求触发的~~、~~应用没起好就 `trigger_http`~~、~~`continue` 带 `waitMs` 时裸返回
`running_timeout` 像失败~~、~~`attach` 不等端口~~(都已修,见下一段;**更正**:`attach` 原本就重试 15 s,只是写死且没告诉 agent,「碰巧赶上」的说法不对)。Bash 沙箱拒绝 `&` / 重定向是 agent 那边的权限,不是我们的。

**停住的来源与端口检查(2026-11-04,`verifyProtocol` 75 项,连跑 3 次全过)**:`wait_for_stop` / `continue` / `step` 的停住结果多两个字段:`servingHttp`(该线程栈上有
`doFilter` 或 `*Servlet*.service` 帧,JDK HttpServer 走 `doFilter`)、`pendingHttp`(`trigger_http` 发出、还没回应的 id);`servingHttp` 为 false 而有未回应请求时带 `note`,说这多半是启动或后台代码。
**这是按栈推断,不是精确归属**:请求转给别的线程(`@Async`)时 `servingHttp` 是 false;多个请求同时未回应时分不出是哪个;不是经 `trigger_http` 发的请求,`pendingHttp` 里没有。
`trigger_http` 先试连端口:没人监听就立刻报错、什么都不发、不进 `status` 记录(应用还被 `resume: false` 挂着时,错误会让它先 `continue`);应用停住时发送,`note` 说明 `continue` 之前没有回应,且此时 `wait_for_stop` 只会返回那次旧停住。
脚本经 stdio 驱动 `mcptarget`(Grails 8,JDK 25.0.2):启动前、挂起时的 `trigger_http` 立即报错(≤0.01 s);`loadDiscounts:8` 与它的闭包 `servingHttp: false`;`priceFor:13` `servingHttp: true`、`pendingHttp: ["r1"]`;响应 200。
**未验证**:那约 15 s 的挂起没有复现,成因未确认(转录已不在);端口已绑定但应用还不应答的阶段,这个修改管不到。「启动停住 + 未回应请求」的 `note` 只在 e2e 的纯 Java 靶子上验过 —— Grails 上 BootStrap 运行时端口还没监听,请求发不出去。

**`attach` 等待与超时说明(2026-11-05,`verifyProtocol` 76 项,连跑 3 次全过)**:`attach` 多一个 `waitMs`(默认 30000,上限 55000,原来写死 15 s),工具说明和 instructions 写明它会一直试到端口打开;`running_timeout` 带上 `pendingHttp` 与 `note`(说明不是失败、哪些请求还没回应,或没有请求在路上)。

**第三次真实 agent(同命令同提示词,2026-11-05)**:根因找对,**36 轮、178 s、$0.47,数字没有比第二次(25 轮、$0.41)好**。单次样本,没有重复;178 s 里有 agent 自己选的 `continue(waitMs: 50000)` 整整等满 50 s;轮数里有它自己加载 skill、被本机 hook 挡的一次 Glob、读 BootStrap 启动期的额外调查。行为上:一次调试器错误都没有,`attach` 第一次就成功,没有误判停住来源、没有过早 `trigger_http`,它自己说 `servingHttp` / `pendingHttp` 分清了哪次停住属于哪个请求。没有留下进程。
**它报的新摩擦(未修)**:`evaluate` 的说明没写 `map[key]` 及键的比较规则,它不敢信 `null`,多走一步看真实的 `rate`;只读模式下不能 `tier.equals('GOLD')` / `containsKey`;一行绑两处只在 `status` 日志里看得到,`set_breakpoints` 的结果里没有;没有「应用已就绪」的信号,于是等满 50 s;`http` 的 `ms` 含断点停住的时间(17056)。
**修了其中两条(2026-11-07,未提交时 `verifyProtocol` 76 项)**:`evaluate` 的说明写明 `map[key]` 的规则(数字 / 布尔 / 枚举键按 Groovy `get` 比较,找不到是 `null`;
带引号的字符串键找不到仍报错);`status` 多一个 `listening`(8080 和 `trigger_http` 用过的端口是否接受连接),`running_timeout` 的 `note` 说端口是否在听。
**0.1.32(pre-release)用户报告已于 2026-11-08 在自己的终端发布**(Claude 这边 `verify-pat` 仍报 `TF400813`,读不到用户的凭据;发布后立刻 `vsce show` 仍只列到 0.1.31(审查中);之后 `vsce show` 已列出 **0.1.32,pre-release,2026-11-08 21:48 UTC —— 已确认**,**别重复发布**;仍未核实从 Marketplace 实际装到的就是它)。准备过程:`package.json` 0.1.32,CHANGELOG 新增一节;`npm test` 37 项全过(`pnpm test` 在 pnpm 11 下因
`ERR_PNPM_IGNORED_BUILDS` 起不来,与本仓库无关;VS Code 现在在 `~/Downloads/Visual Studio Code.app`,GSP 测试的 `VSCODE_BUILTIN_EXTENSIONS` 要指那里);
lint 0 error / 12 warning;`.vscodeignore` 加了 pnpm 11 生成的 `pnpm-workspace.yaml`(否则进 vsix)。vsix 15 个文件,已装进那个 VS Code。
**真实窗口验证**(dco 经脚本驱动 —— 会话里的 dco MCP 断开,另起 `dco mcp` 转发;`mcptarget`,Grails 8.0.0,JDK 25.0.2):状态栏 Debug 启动 → 启动期停在
`loadDiscounts:8`(BootStrap 调用)、再停闭包 → Continue → 请求停在 `priceFor:13`;Variables `amount = 100`、`tier = GOLD`、`this.discounts` 展开为 `GOLD = 0.20`;
Watch `amount * 2 = 200`、`discounts[tier] = null`、`discounts['GOLD'] = 0.20`;Debug Console `customer.toUpperCase()` → `"VIP-ANN"`、`tierOf('bob')` → `STANDARD`(在应用里执行);
悬停 `amount` 显示 `100`;Continue 后响应 `{"customer":"vip-ann","price":100}`;Stop 后 5005 / 8080 释放。断点在附加时就已绑定(没看到先空心),因为类已加载。
**驱动时的坑**:这台 VS Code 开着 Vim 模式,命令面板没打开时打的字会进编辑器(出过一次,缓冲区被标改动,已 Revert,磁盘文件 md5 未变);dco 不认 F5 / F9 等功能键;
`type_text` 在 Debug Console 输入框里会打两遍,用剪贴板 + `cmd+v`。**未验证**:F5 键本身、Grails 7(这两项 2026-12-23 已验)、Windows / Linux。
**已知的不稳定(未修)**:`GroovyEndToEndChecks` 的「求值被锁挡住、恢复持锁线程」检查在机器满载时(load 32 / 10 核,有虚拟机在跑)约 3/9 失败:
预热求值受 `evaluateTimeoutMs: 1000` 约束,冷 Groovy 编译超时。改成 3000 仍在 10 次里失败 2 次,改动已撤回。说明满载时 Debug Console 第一次求值也可能超过默认 5 s。

**这次的修改**(`verifyProtocol` 73 项,连跑 3 次全过;新 e2e 靶子 `Prices`):`BigDecimal`(含超出 long 的,读 `intVal`)、`BigInteger`
(`signum` + `mag`)、枚举(`java.lang.Enum.name`)按值显示,读字段不调用;`BigDecimal` / `BigInteger` 是叶子(不再能展开内部字段)。
map 条目多一个 `keyType`(DAP variable 的额外字段,MCP `variables` 透传);非 String 键的名字带类型,如 `STANDARD (Prices.Tier)`、
`7 (Integer)`,String 键仍是裸名(`params` 不变)。`map[key]` 的键是枚举 / 装箱值 / int 字面量时遍历条目比较(这几类的 `equals`
不用跑就知道),**找不到返回 `null`**(与 Groovy 一致);其它对象键拒绝并说明要跑 `equals()` / `hashCode()`(可执行,
`--allow-run-code` / Debug Console 会转给 `TargetEvaluator`)。字符串键的行为没变(找不到仍报错)。**未验证**:真实 VS Code 窗口里的显示。

### 已修(2026-10-26)

1. ~~**`configurationDone` 放掉刚宣布的断点停止**~~ —— 现象:收到 `stopped`,但 `stackTrace` 是空的(线程其实在跑)。
   最早表现为新加的 `stepOut` e2e 偶发失败(约 16 次里 4 次,之后 65 次没再出现)。**根因**:`suspend=y` 目标的启动挂起
   以 `VMStartEvent` 事件集送达,事件循环在 attach 时就把它恢复了(临时日志确认,`configured=false`);`onConfigurationDone`
   先回响应、再 `resumeTarget()`,后者恢复「当前挂着 VM 的事件集」—— 目标若在 `configurationDone` 之前、或在回响应与恢复之间
   撞上断点,恢复的就是那个断点的事件集。**证据**:在回响应与恢复之间注入 300ms 延迟,6 个停在断点的 e2e 全部稳定失败,报错相同。
   **修法**:`onConfigurationDone` 不再恢复任何东西(那次恢复正常情况下本来就是空操作)。新增确定性的回归检查
   (`configurationDone does not resume a stop that was already announced`:放行目标、等到 `stopped`、再发 `configurationDone`、取栈),
   旧代码上稳定失败,修复后通过。修复后 `verifyProtocol` 连续 20 次全过,满 CPU 负载下 10 次全过。**未验证**:真实 VSCode / Grails 靶子。
2. ~~**启动期断点可能会漏**~~(2026-10-31 已修)—— 事件循环原来在 attach 时就恢复 `VMStart` 事件集,于是 attach 到
   `setBreakpoints` 之间执行的代码不会停。**更正此前的说法**:这**不是**「`BootStrap` 断点停不住」—— VS Code 在 attach 后几毫秒内
   就下断点,主类加载都比它慢(实测:先下断点再等,`main` 第一行照样停住),Grails 的 `BootStrap` 更是几秒后才跑。真正受影响的是
   **慢客户端**:一个 attach 之后过几秒才下断点的 agent(MCP 入口就是这样),应用会先跑过去。**修法**:`VMStart` 事件集在
   `configurationDone` 之前**留着不放**(`startSet`,与 `configured` 同受 `startLock` 保护),`configurationDone` 只恢复它。
   **行为变化(用户同意)**:目标在 `configurationDone` 之前不运行,所以下断点时类往往还没加载,断点先是未验证、类加载时再绑上。
   测试相应改了:`attachAndHit` / `attachOnly` 不再在下断点前等目标打印 ready;新检查「慢客户端」:attach 后等 1.5 s 才下
   `main` 第一行的断点,旧代码上目标已经跑过去(检查失败),新代码上停在第 3 行。`verifyProtocol` 67 项连跑 5 次全过;
   E7 脚本用新 jar 在 `dbgtarget8` 的真实 `bootRun --debug-jvm` 上 24 项全过。**未验证**:真实 VS Code 窗口。
   **顺带发现(未修)**:`BreakpointBinder` 先扫已加载的类、再建 ClassPrepare 请求;一个类恰好在两步之间加载,断点就永远绑不上
   (改测试的中间状态里旧代码因此超时过)。启动阶段现在不会再遇到(VM 挂着);运行中的应用理论上仍可能。
3. **发现,未处理:目标退出后 `disconnect` 可能没有响应。** `run()` 每读完一条请求检查一次 `running`;若处理某条请求期间目标退出,
   循环直接结束,之后的 `disconnect` 不会被读到。只在人为注入延迟时看到;VSCode 对没有响应的 disconnect 有超时。

4. **表达式求值第一阶段(E1)**(新增,不是修复)—— `jdi/Expression.java`:手写递归下降解析器 + 语法树,在适配器侧
   读帧求值。支持:数字 / 字符串 / `true` `false` `null` 字面量;`+ - * / %`(Groovy 数字规则:小数字面量与 `/` 是
   `BigDecimal`,`0.1 + 0.2` 得 `0.3`,`100 / 8` 得 `12.5`);字符串 `+` 拼接;比较;`&& || !`(短路);三元、Elvis、`?.`;
   负下标、算出来的下标;`size()` / `length()` / `isEmpty()` 与 Groovy 真值 —— 都**读字段**(`ArrayList` / `HashMap` 的
   `size`、`HashSet` 的 `map`、Grails `params` 的哈希表),不调用。纯路径表达式仍返回目标自己的值(类型、可展开与原来一致)。
   **拒绝**(按名字):其它方法调用、`new`、闭包、赋值、`in` / `as` / `..` / `<<` 等、GString 插值、两个不同对象的 `==`
   (那要跑 `equals()`)、对象参与运算。替换了 `onEvaluate`、条件断点(**`Condition` 已删**,条件写错时下断点就在
   断点 message 里说明原因)、logpoint 的 `{…}`。`PathEvaluator` 只剩 `resolveRoot` / `step`。
   **行为变化**:原来对象与字面量的 `==` 一律按身份比较(于是 `status == 'ACTIVE'` 对枚举永远是 false),现在报「需要执行
   `equals()`」,条件断点因此会停并在 Debug Console 说明。**已知限制**:GString、
   `asBoolean()` 重写看不到(普通对象一律算 true)。(`BigDecimal` 超出 long、整数键的 map 两条限制 2026-11-01 已去掉,见「已做(2026-10-31)」后的接入测试一段。)**验证**:`verifyProtocol` 57 项(假帧单元 + 纯 Java
   目标 e2e:Watch `x + 2`、`s.length()`、`list.size()`、`&&` 条件、logpoint `{x + 1}`、条件写错时的 message)。
   **未验证**:Grails 靶子、真实 VSCode 窗口。jar 从 101 KB 涨到 127 KB。

5. **表达式求值第二阶段 E3 / E4:在目标里执行**(新增)—— `jdi/TargetEvaluator.java`。Debug Console(与默认的 Watch)里
   第一阶段读不出来的表达式,用**目标自己的** `GroovyShell` 执行:先读帧(调用会让旧帧作废);停用全部断点 / 异常 / 单步 /
   方法进出 / 数据断点请求,结束后恢复(否则撞上断点调用永远不返回,E0 实测);局部变量与闭包捕获的变量**解包** `Reference`、
   装箱后放进 `Binding`;表达式包成 `{ -> expr }`,delegate 是停住的对象(闭包帧里是闭包对象),所以裸字段名 / 方法名可用;
   `this` 改写成绑定变量(闭包帧里是外层对象,不是闭包);类加载器用帧所在类的,应用类可按名字引用;`GroovyShell` 未加载时
   (纯 Groovy 程序就是,Grails 里已加载)经 `Class.forName` 加载;GString 结果显示成文本;表达式抛的异常报成
   `类型: 消息`。事件循环在求值期间不宣布任何停止(只处理类加载)。新建对象都 `disableCollection`,结果钉到下次恢复。
   **E4**:attach 参数 `evaluateTimeoutMs`(默认 5000)。超时后若求值线程在等 Java 锁,**只恢复持锁线程**,在 Debug Console
   说明「应用不再完全暂停」,再等一轮;找不到持锁者则报错并带上线程状态和位置,提示点 Continue。
   **分流**:hover 只读;赋值永远拒绝(不执行);目标里没有 Groovy(纯 Java)时保留第一阶段的报错原话。
   **验证**:`GroovyEndToEndChecks`,测试时用 Gradle 缓存里的 Groovy 4.0.33 与 5.1.3 现场编译一个 `.groovy` 目标,两版各 5 项:
   调用 / Watch / GString / 裸方法名 / `this` / 结果可展开 / 异常 / 未知名字 / hover 不执行 / 赋值拒绝 / 求值后帧与局部变量仍对;
   闭包帧里的捕获变量与 `this`;求值时断点不触发、之后照常触发;持锁死锁被恢复持锁线程解开;`evaluateWatchRunsCode: false`。
   修改后连跑 10 次全过。**已知限制(实测)**:求值可能被**另一个停住的、正在加载类的线程**挡住 —— 不是 Java 锁,找不到持有者,
   只能报错让用户 Continue(曾在靶子里 holder 线程活跃时偶发,约 1/10;靶子已改成其它检查停下时没有第二个线程)。
   超时放弃的求值仍在目标里跑时,事件循环继续放行事件,Continue 之后、它跑完之前别的线程撞上断点不会显示(推断,未测)。
   **未验证**:Grails 靶子、真实 VSCode 窗口(E7);扩展侧还没有把这两个 attach 参数做成设置(E6)。jar 141 KB。

6. **E6:扩展侧设置** —— `grails.debug.evaluate.watchRunsCode`(默认 true)、`grails.debug.evaluate.timeoutMs`(默认 5000),
   作为 attach 参数 `evaluateWatchRunsCode` / `evaluateTimeoutMs` 交给适配器;三条入口都带上:`launch.json` 的 attach
   (`resolveDebugConfiguration`)、launch / Debug App 交出去的 attach(`attachConfiguration`)、Attach to Running App。
   `launch.json` 里显式写的值优先;两个调试类型的 attach / launch 都声明了这两个属性。mock vscode 的测试工具抽到
   `test/unit/helpers/activate.js`(可注入设置值),新测试 `test/unit/evaluate-settings.test.js` 6 项。README 新增「Expressions」一节。
   **E7(脚本驱动,2026-10-26)**:新构建的 jar(141016 字节)经 DAP stdio 连 `dbgtarget8`(Grails 8.0.0,JDK 25.0.2),
   断点在 service 闭包(`$__tt__compute_closure3.doCall:11`)、`$tt__compute:13`、controller `index:9`,**20 项全过**:
   闭包里捕获变量与 `this`(= service)、`@Transactional` service 的裸方法 `compute(2)`(闭包断点没有触发)、Watch 里的 GString、
   controller 里注入的 `exampleService.compute(4)`、`params` / `request`、按名字引用应用类、hover 不执行、赋值拒绝、未知名字的报错、
   求值后帧仍可用、求值期间没有宣布停止、请求最终返回原结果 `{"result":6}`;在应用里执行的每次 33–67 ms。
   驱动脚本在会话 scratchpad(临时)。**未验证**:Grails 7(那台机器上没有靶子,2026-12-23 在 7.2.5 的真实窗口里验过 `evaluate`;Groovy 4 当时只在 `GroovyEndToEndChecks` 的纯 Groovy 目标上验过)、
   真实 VSCode 窗口、GORM 动态方法(`dbgtarget8` 没有 domain class)。

### 已修(2026-10-11)

**前两条都只用脚本驱动的 DAP 客户端在 Grails 7.2.3 与 8.0.0(JDK 21)上验过,没在 VSCode UI 里跑过。
证据日志在会话 scratchpad,是临时文件。`server/` 现在有无依赖的 `verifyProtocol` 检查
(见「开发」),已覆盖 juli 排除与逐变量跳过这两个回归的守卫。**当时未覆盖**:`stepOut`(`stepIn` 只测了 `continued` 的顺序)、
异常断点、class-prepare 晚绑定路径(后来都补上了:2026-10-25 的三个 e2e,2026-12-23 的 `StepChecks`);闭包 bci 1 的真实 Groovy 情形在检查里只是代理模拟;
Grails 的 S1–S10 矩阵是 scratchpad 里手动的 harness,不在 `build` 里。**

1. ~~**冷 JVM 下 `stepIn` 跳过闭包**~~ —— 全新 JVM 的第一个请求里,在 `.each` 行 `stepIn` 不进闭包,
   而是停在同一行 / 下一行。**根因**(7、8 上冷、热各 trace 一遍):Groovy 首次使用的初始化链
   `new Closure` → `MetaClassImpl.addProperties` → `Introspector.getBeanInfo` → `Class.forName`
   → Tomcat `WebappClassLoaderBase.loadClass` → `org.apache.juli.logging.DirectJDKLog.isTraceEnabled`
   把 step 落在一个项目之外、且比起点更深的帧上;`onStepDone` 对它发 `STEP_OUT`,而 step out
   **不会回到被打断的那次调用**,而是把那次调用的剩余部分整个跑完(整个 `each`,含闭包体)。
   **修法**:`server/src/main/java/org/groovydap/DebugSession.java` 的 `DEFAULT_STEP_EXCLUDES`
   加 `"org.apache.juli.*"`(一个 token + 注释)。
   **验证**(并入前的本地 adapter;冷、热各一遍,7、8):`.each` 行 `stepIn` 落 closure3:23(i=1,2,3);嵌套 `stepIn` 落
   closure4:31 再 closure5:32;其余用例(普通 `stepIn`、`@Transactional` 不进入且不挂、`stepOut`、
   `next` 无重复)不变。
   之前「闭包类还没加载」的解释是错的 / 不充分;冷、热的 3 帧深度差(7:95 对 92,8:81 对 78)只是
   第一个请求多出来的帧,不是成因。
   试过更通用的规则(重新 step into 那个更深的不可用帧):在 scratch 构建里只修好第二次出现,
   需要更多状态,**没采用**。
   **残留弱点(未测)**:第一次调用里、处在被排除调用链下的**其它**未排除的项目外帧会得到同样的
   处理(例如 Jetty / Undertow 的 class-loader logger)。
2. ~~**变量面板 `InconsistentDebugInfoException`**~~ —— 进入外层闭包(`closure4.doCall:31`,bci 1)
   时每次都出现,局部变量显示 `<error>=InconsistentDebugInfoException`。**根因**:
   `StackFrame.getValue(i)` 抛 `InconsistentDebugInfoException`;原代码一次 `frame.getValues(locals)`
   批量读全部局部变量、包在一个 try 里,一个坏变量就让整个面板变成 `<error>`。`closure4.doCall`
   (7、8 相同)的 LocalVariableTable 里 `i` 出现两次:`Reference` 类型的 `i` 在 slot 2,起点 bci 1、
   长度 58,而 `astore_2` 到 bci 9 才执行,所以 bci 1 时该 slot 是空的,VM 拒绝读;原来的 Object
   参数 `i`(slot 1)只在 bci 0 有效。`closure3`(无装箱)和 `closure5` 的 `j` 没问题。
   **修法**:`server/src/main/java/org/groovydap/jdi/Variables.java` 改成逐个 `frame.getValue`,
   只捕获 `InconsistentDebugInfoException` 并跳过该变量。
   **结果**:不再有 `<error>`;`closure4:31` bci 1 时面板不显示局部变量(`this`、其它局部变量照常),
   `i` 在 bci 58 重新出现(i=1)。
   **诚实的局限**:退回读同名参数试过,JDI 拒绝(`IllegalArgumentException`,`i is not valid at
   this frame location`),所以用户在那一次停下时看不到 `i`。
   **未验证**:JDWP 的错误码本身(机制由表和 `astore_2` 的位置推断,抛出点和字节码已确认)、
   其它装箱参数的形状、VSCode UI。
3. **只读变量求值**(新增,不是修复)—— **合并 origin/dev 之后用的是 origin/dev 的实现**:`jdi/PathEvaluator.java`、
   `jdi/MapReader.java`、`Variables.describeResult`、`DebugSession.onEvaluate`;能力 `supportsEvaluateForHovers=true`。
   (合并前本地写过一套 `PathExpression` / `EvaluationException` / `Variables.evaluate`,已随合并删掉。)
   Watch / hover / Debug Console / logpoint / 条件只**读**变量路径,不在目标里跑任何代码:标识符、`this`、`a.b.c`、
   `list[0]`、`map['k']`、`map.k`、`arr[1]`;查找顺序:帧局部变量 → `this` 字段 → 帧类静态字段 → Grails scope。
   调用、运算符、闭包按名字拒绝(`method calls are not supported: ...` / `operators are not supported: ...` /
   `closures are not supported`);未知名字报 `no local, field or request attribute named <name>`;
   尚未填充的 `Reference` slot(`closure4.doCall:31` bci 1)报 `'<name>' is not readable at this point (it is initialised
   later in this method)`(**合并时移植的修复**:origin/dev 原来把这个异常吞掉,于是误报成上一条)。
   **引号里的运算符字符不算运算符**(`params['user-id']`、`map['a/b']`、`headers['x?y']`、`map['a]b']`;合并时移植,`EvaluateChecks` 有测试)。
   ~~整数键的 map(`m[7]`)读不了~~(2026-11-01 起按 Groovy 的 `get` 语义查:int 字面量找 `Integer` 键);没有 200 个元素的上限(那是面板的,不是求值的)。
   **验证**:合并前的本地实现在 Grails 7.2.3 与 8.0.0 上用脚本驱动 DAP 客户端验过;用户在真实 VSCode 里见到 Watch `a = 100` 与
   Locals `a = 100` 一致(截图,2026-10-11;当时是本地实现)。合并后:`verifyProtocol` 的 EvaluateChecks(JDI fake)与
   EndToEnd(真实 JVM)。合并后的 Watch / hover 2026-11-08 在真实窗口里验过(8.0.0)。**未验证**:VSCode 是否会在 frameId 还不存在时就发 `evaluate(context=watch)`。
4. ~~**`scripts/build-server.js` 吞 gradle 错误**~~ —— 现在失败时报原因、命令、cwd、提示和退出码。
   已在 scratch 场景里覆盖,**没有**在真实树的失败路径上跑过。
5. ~~**扩展激活失败:调试类型 `groovy` 与别的扩展冲突**~~ —— `marlon407.code-groovy@0.3.0` 也为
   `groovy` 注册了 debug adapter factory,而 VSCode 每个 type 只允许一个 factory,于是我们的
   `activate()` 在建 status bar 之前就抛
   `a DebugAdapterDescriptorFactory can only be registered once per a type`,Grails 按钮 / 命令
   一个都没出现(在 extension host 日志里**已验证**)。**修法**:调试类型从 `groovy` 改名
   `groovy-dap`(`package.json` 与 `extension.js` 的 `DEBUG_TYPE`);`activate()` 现在能扛过这类冲突
   (窄 try/catch,写到「Grails - Debug」output channel,弹一条点名冲突扩展的警告)。设置
   `grails.debug.adapter` 的取值仍是 `groovy` / `java`,`groovy` 映射到 `groovy-dap`。
   **用户可见**:新的 `launch.json` 写 `"type": "groovy-dap"`。
   **兼容别名(2026-10-12,未提交)**:0.1.29 及以前的 `"type": "groovy"` 在没有别的扩展占着 `groovy` 时继续可用 ——
   `package.json` 多一条 `type: "groovy"` 的 debugger(label 带 legacy;同 `languages` / `configurationAttributes`;
   **没有** `initialConfigurations` / `configurationSnippets`,所以 Select debugger 与 launch.json 模板仍只给
   `groovy-dap`)与 `onDebugResolve:groovy`;`extension.js` 的 `registerLegacyDebugType` 用同一个
   `makeAdapterFactory` 与同一个解析逻辑注册 `groovy`(解析时在「Grails - Debug」打一行建议改用 `groovy-dap`);
   `isGroovyDebugType` 让双启动保护、`grails.attach` 的重复附加检查、launch 会话结束时停应用都认两个名字。
   **`groovy` 已被别的扩展占着时**:注册抛 `can only be registered once`,只往「Grails - Debug」写一行
   (`legacy debug type "groovy" is owned by another extension; use "type": "groovy-dap" in launch.json`),不弹窗,
   也**不**给 `groovy` 挂解析器和异常解释 tracker(免得碰别人的会话);`groovy-dap` 那条警告逻辑不变。
   `registerExceptionExplainer(vscode, context, debugTypes)` 多了第三个参数(默认 `['groovy-dap']`)。
   **只用 mock 的 vscode 验证**(`test/unit/legacy-debug-type.test.js`,8 项)。**未验证**:真实窗口里 Select debugger 在两个
   debugger 条目下长什么样;VS Code 是否接受两个指向同一 adapter 的 debugger 声明;没装 Code Groovy 的机器上
   `groovy` 配置是否真的起会话。
   提交 fd9e1db。**未验证**:新类型下 `.groovy` 断点在所有环境里都能被接受;Code Groovy 是否仍会干扰 F5。
   下拉里那条 "Groovy / Grails..." 是 Code Groovy 自己的,不是我们的。
   另:Code Groovy 自己的 Gradle init script(classpath resolver)在 Grails 项目上会在**它自己的**
   output channel 里报无害的 `Cannot mutate the state of configuration ':compileOnly'` 警告 ——
   不是我们的,无需处理。
6. **类重载后断点重新绑定**(新增,不是修复)—— 用户 2026-10-11 在**真实 VSCode 窗口**里用新 build 观察到:
   改 `ApplicationController.groovy`(`int a = 100` → `int a = 300`)并重启 / 重载该类后,第 14 行的
   断点停下时 Locals 与 Watch 都显示 `a = 300`;Debug Console 打出
   `[groovy-dap] com.example.ApplicationController was prepared again; dropping 1 stale request(s)` 与
   `[groovy-dap] bound ApplicationController.groovy:14 -> com.example.ApplicationController.index (bci 44)`
   (旧类那次是 bci 62)。即:类重载 → 断点重新绑到新类,新值可见。**只验了这一个场景**(Grails 8 测试
   项目 `dbgtarget8` 的 `index()` action)。
   **让应用加载新类的触发方式不清楚**(手动 `./gradlew classes`、continuous build、devtools 自动
   重编译都有可能)。此前的观察 —— 改了源码后运行中的应用仍显示旧值 100 —— 说明**只保存源码不会生效**。
   同一截图的 Call Stack 里有 Live Reload Server / File Watcher 线程(提示可能是 Spring Boot
   devtools,**推断,未核**)。
7. **修改变量(`setVariable`)**(新增,不是修复)—— **合并 origin/dev 之后用的是 origin/dev 的实现**:`jdi/ValueFactory.java`、
   `Variables.Node.set`、`DebugSession.onSetVariable`;能力 `supportsSetVariable` = true;**`supportsSetExpression` 不设**
   (Watch 里改值延后:合并前本地有一套 `setExpression` / `ValueParser`,有意没带进来)。
   **能改**:局部变量、实例字段、数组元素;基本类型与 `String`;**装箱类型 / `Object` 槽也能改**:数字、`true` / `false`、字符被读成对应的
   装箱值,这要在目标里对 8 个 JDK 装箱类之一调用 `valueOf`(§7.8;`WriteChecks` 把「只跑过这 8 个类的 valueOf、单线程、一个基本类型参数」钉住)。
   被闭包捕获的变量(`groovy.lang.Reference`)改的是盒子里的 `value`,盒子本身不换。`final` 字段由 JVM 拒绝
   (`could not set fixed: java.lang.IllegalArgumentException: Cannot set value of final field`,真实 JVM 的 e2e 里验过)。
   **新值**:字面量。十进制数(**不支持十六进制和 `L` 后缀**)、`true` / `false`、`'c'`、`"text"`(**不处理转义**:`"a\"b"` 会保留反斜杠)、`null`;
   范围检查,不静默收窄(`int ← 3.5`、`byte ← 300` 拒绝)。
   **与合并前本地实现的行为差异**(读 remote 代码并用 fake / 真实 JVM e2e 看到,**没有向用户确认**):`String` 槽接受不带引号的 `7`(得到 `"7"`,本地会拒绝);
   非装箱、非 `String` 的引用类型槽(`demo.Widget`、`List`、`BigDecimal`、`Number`)写数字时,会先在目标里 `Integer.valueOf` 出一个盒子,再被 JVM 拒绝
   (多一次无害的调用,报 `could not set ...`);没有对合成局部变量 / 字段(`$callSiteArray`)的拒绝(本地有;remote 代码里没有这一检查,未实测)。
   **验证**:合并前本地实现 —— `verifyProtocol: 44 passed, 0 failed`(当时),Grails 8.0.0 与 7.2.3 测试靶子的 scratch 副本上停住时设 `a=7`、
   `b=true`、`d=2`、`s="new \"q\""`、`arr[1]=99`,continue 后 HTTP 响应显示新值;用户在真实窗口确认「改值可以了」(本地实现)。
   合并后:fake 检查 + 真实 JVM 的 e2e(`x`、`flag`、`ratio`、`ch`、`label`、`gone`、`boxed`(`Integer` ← 7,真的调了 `valueOf`)、`nums[1]`、`hold.count`,
   目标打印出新值)。合并后的 `setVariable` 2026-12-23 在真实窗口里经 DAP 请求验过(7.2.5 / 8.1.1)。**未验证**:双击改值发的是哪个请求。
   **仍未实现(T2)**:一般表达式求值、非字面量赋值、改对象 / 集合、Watch 里改值。
8. **JDK 自动发现**(ca3e2fc)—— 起因是观察到过一次:运行中的 VSCode 的 PATH 是
   `/usr/bin:/bin:/usr/sbin:/sbin`、没有 `JAVA_HOME`,`gradlew` 撞上 macOS 的 `/usr/bin/java` 桩
   (`Unable to locate a Java Runtime`)。**更正(2026-10-12)**:这不是 Dock / `open -a` 启动的通则 ——
   VSCode 通常自己解析登录 shell 环境(`launchctl getenv JAVA_HOME` 为空,但 plugin host 里仍有
   `JAVA_HOME=~/.sdkman/candidates/java/current`)。那次失败的**成因不明**(可能是 VSCode 的
   shell 环境解析失败或超时,**未验证**);这里的搜索是它不解析时的兜底。
   `findJdk` 顺序:`grails.debug.javaPath`、`grails.run.env` / 进程环境里的 `JAVA_HOME`、macOS
   `java_home`、SDKMAN、各平台安装目录(含 Homebrew / Linux / Windows)、`PATH` 上的 `java`(排除那个桩)。
   只补缺口,不覆盖用户已设的值。adapter 需要 Java 17+ 且带 `jdk.jdi`;找不到时报一条清楚的错并列出
   三条出路;`grails.debug.javaPath` 无效时对 adapter 报错。用户也可设 `grails.run.env`
   `{"JAVA_HOME": ...}` / `grails.debug.javaPath`,或从终端用 `code .` 启动 VSCode。
   **已在真实窗口验证**(2026-10-12,`env -i` 启动的 VSCode:无 `JAVA_HOME`,
   `PATH=/usr/bin:/bin:/usr/sbin:/sbin`):应用照样起来,Output「Grails - Debug」打出
   `using JDK ~/.sdkman/candidates/java/current (~/.sdkman/candidates/java)`,
   attach 成功,断点命中。`PATH` 完全清空时 `gradlew` 自己就失败(`uname: command not found`),是人为
   情形,不处理。**未验证**:Windows / Linux 路径。
9. **launch 配置「Grails: Debug App」**(2cb7cee)—— Run and Debug 下拉(Dynamic
   `DebugConfigurationProvider` + initial configuration / snippet;标签 "Grails (Groovy debugger)");
   Grails 工作区里没有 `launch.json` 时按 F5 经共用的 `launchDebuggee()` 起 `./gradlew bootRun
   --debug-jvm`,再把 attach 配置交给 VSCode;已有监听时 attach 而不是再起一个;超时 / 提前退出会停掉
   我们起的进程;结束会话会停应用。launch 属性:`projectDir`、`args`、`env`、`startTimeout`、
   `sourcePaths`。`debugPort` 不可配(Gradle 写死 5005)。
   **真实窗口验证(2026-10-12,dc-octo,Grails 8.0.0 / JDK 21.0.10)**:Run and Debug 按钮 → 「Select
   debugger」quick pick(9 项:1 「Grails (Groovy debugger)」[Suggested]、2 「Groovy / Grails」[Code
   Groovy 的]、「More ... options...」若干含「More Grails (Groovy debugger) options...」、「Install an
   extension for Groovy...」)→ 选「Grails (Groovy debugger)」立刻起 `./gradlew bootRun --debug-jvm`;
   约 10 秒内 JDWP 5005 与应用 8080 都起来;Debug Console:`[groovy-dap] attached to localhost:5005
   (OpenJDK 64-Bit Server VM 21.0.10)`、`bound ApplicationController.groovy:14 -> ...index (bci 63)`;
   请求 `http://localhost:8080/` 停在第 14 行,Locals / Watch `a = 300`;Continue 继续;status bar 的
   Stop 约 5 秒内释放 5005 / 8080,弹 toast「Grails debug process exited with code 143」。之后重启时按钮
   直接启动、不再弹 picker(VSCode 记住了选择)。
   「No Configurations」下拉里有「Grails (Groovy debugger)...」;点它出「Select Launch Configuration」,
   当时里面有**两个**同名的 `Grails: Debug App`,一个是工作区文件夹(dbgtarget8)的,一个是 "user settings" 的
   (用户没选,没有生成 `launch.json`);此重复已修,见第 11 条。
   **双启动保护**:status bar 的 Debug 起来并 attach 后,再启动 launch 配置,弹警告「The running Grails app
   already has a debugger attached.」,没有第二个 bootRun(进程数不变)。
   **当时没测**:F5、F10/F11 按键(2026-12-23 已验)、hover(2026-11-08 已验)、Windows / Linux(仍没测)。
10. **status bar 只在 Grails 工作区显示**(b492a5e)—— `looksLikeGrailsProject`:顶层有 `grails-app`
   目录,或 `gradle.properties` / `build.gradle` / `build.gradle.kts` 里含 "grails"(不分大小写)。
   用户在真实窗口里见到按钮能出现。**已知弱点**:只是提到 grails 的普通 Gradle 项目会误判;子目录里的
   Grails 应用识别不到;多根工作区只看 `workspaceFolders[0]`。后续 TODO:收紧匹配、往下找一层。
11. ~~**「Select Launch Configuration」里有两个同名的 `Grails: Debug App`**~~(2026-10-12 的修复,
   `extension.js`)—— 起因:VSCode 对每个 launch 来源都问一次动态配置提供者,包括没有工作区文件夹的
   "user settings";提供者在 `folder` 为 undefined 时也返回了配置,于是出现重复。**修法**:`folder`
   为 undefined 时返回 `[]`,只给工作区文件夹提供。**真实窗口验证**(2026-10-12,用 dc-octo(dco)
   驱动用户的真实 VSCode:`dbgtarget8` 窗口,Grails 8.0.0,JDK 21.0.10,装的是用工作区当前树 = HEAD + 本条 +
   第 12 条构建的 vsix,`vscode:prepublish` 重建了 jar,所以字节与 `dist/` 不同但条目相同,装完 Developer:
   Reload Window):reload 后 status bar 出现 Grails 与 Debug 按钮;Run and Debug 下拉 →「Grails (Groovy
   debugger)...」→「Select Launch Configuration」现在**只有一项** `Grails: Debug App  dbgtarget8`
   (之前两项,其中一项 "user settings");Esc 关掉,没选,没生成 `launch.json`。
   status bar 的 Stop 约 1 秒内释放 5005 / 8080,没留下 groovy-dap / bootRun / dbgtarget8 进程。
12. ~~**其它线程在单步后仍显示 PAUSED**~~(2026-10-12 的修复,`server/` 的 `DebugSession`)——
   现象:单步后 Call Stack 面板里其它线程一直标 PAUSED,而应用其实在响应。**修法**:对 `next` /
   `stepIn` / `stepOut` / `continue`,在回应之后、**resume 之前**发 DAP `continued` 事件,带
   `allThreadsContinued=true`(此前单步没有这个事件,`continue` 的则发得晚)。`verifyProtocol` 当时
   **45 项**(新增一个端到端检查:断言每次单步 / continue 恰好一个 `continued`,且排在下一次停之前;
   据告知该检查在没有修复时会失败)。**合并后**这条在 origin/dev 的 assist 式 step over / step into 上同样成立:检查覆盖 `next`、`stepIn`、`continue`,`verifyProtocol` 现为 44 项,见「开发」。**真实窗口验证**(2026-10-12,dc-octo(dco),同第 11 条的 vsix):
   从侧边栏 Run and Debug 按钮启动;请求停在 `ApplicationController.groovy:14`,Call Stack 里
   `http-nio-8080-exec-1` 为 PAUSED ON BREAKPOINT,其它线程(Catalina-utility-2、container-0、Live Reload
   Server、File Watcher、http-nio-8080-exec-2、-3)为 PAUSED;点 Step Over 后(请求跑完,HTTP 200)Call
   Stack 头显示 "Running",所有线程(Catalina-utility-2、container-0、Live Reload Server、File Watcher、
   exec-1..exec-6)显示 RUNNING。**没验证**:单步之后再 Continue 的路径(竞态假设没被触发);「`continued`
   发得晚」那种竞态仍**未复现**。

### 已修(2026-08-31)

1. ~~**build output 里满屏 ANSI escape**~~ —— OutputChannel **不是终端,不渲染 ANSI**,Boot 的
   `%clr` 色码于是以字面文本出现(红色 `ESC` 块 + `[0;39m` 包住每个字段)。stdout 已经重定向
   到文件仍然有色 —— Boot 的着色不看 stdout 是不是 tty。改为在读出侧剥:CSI / OSC / 双字符
   escape 三条 replace,另加 `escHold` 留住被一次读劈成两半的 escape 尾巴。行解析器吃的也是
   剥完的文本,`dt_socket` 那条匹配不受影响。**已实机验证**:剥掉后 VSCode output 面板用它自己
   的 log 着色器染色(时间戳绿 / INFO 蓝 / WARN 红),跟主题走,比原来更好读。
2. ~~**status bar 的绿色按钮在蓝底上看不清**~~ —— `charts.green` / `charts.red` 是给编辑器背景
   调的,status bar 背景是主题 accent 蓝(调试中还会换成 VSCode 自己的调试色),绿字在上面比白字
   更糊。四个 item 的 `.color` 全去掉,走默认 `statusBar.foreground`,含义交给图标
   (`$(play)` / `$(debug-alt)` / `$(debug-stop)`),跟 VSCode 自带 run/debug 一致。
3. ~~**`server/gradlew` 在 git 里是 `100644`**~~ —— 没有可执行位。Windows 上无感,macOS 上
   `npm run build:server` 直接 EACCES,而脚本只打一句 `server build failed` 把真实错误吞了。
   已 `git update-index --chmod=+x`。~~`scripts/build-server.js` 吞错误这件事没修~~ —— 已修,见「已修(2026-10-11)」第 4 条。

### 已修(2026-08-30)

1. ~~`setTimeout(..., 3000)` 竞态~~ —— 改为盯 stdout 等
   `Listening for transport dt_socket at address: <port>` 出现再 attach,端口也从该行取。
   加了「只认第一次」的守卫:`server=y` 的 JDWP agent 在调试器断开后会**再打印一遍**这行。
2. ~~`exec` 应换成 `spawn`~~ —— `runApp` / `debug` / 那 199 条命令全部改用 `spawn`,不再受
   `maxBuffer` 默认 1 MB 的限制(超限会**直接杀掉子进程**)。
3. ~~环境变量不透传~~ —— 新增设置 `grails.run.command` / `grails.run.debugCommand`
   (自定义启动命令行,给 `run_dev.sh` 这类包装脚本用)、`grails.run.env`(注入的环境变量)、
   `grails.run.args`(附加给 bootRun 的参数)。
4. ~~**199 条命令一条都没真正执行**~~ —— helper 拼的是 `gradlew -Pargs="<name>"`,
   **完全没有任务名**;`-P` 只设项目属性,Gradle 于是回落到默认任务(未配置即 `help`)。
   已按名字形态分流:**带连字符的走 `grailsw`**(Grails CLI wrapper,Grails 3+ 生成的项目
   都自带,首次使用会自己下载对应版本的 CLI);其余是真正的 Gradle 任务名,走 `gradlew`。
   顺带:输入框按 Esc 取消现在会中止,以前会照跑;参数现在作为独立 argv 传,不再需要拼
   `-Pargs="..."` 那种带引号的单字符串。

   **已在 Grails 7.2.3 上实测**:老形式 `gradlew -Pargs="build"` 只跑出 `:help SKIPPED`;
   `gradlew runCommand -Pargs="create-controller Book"` 报
   **`Command not found for name: create-controller`** —— `runCommand` 跑的是应用自己的
   `ApplicationCommand`,代码生成命令不是那类东西;而
   `grailsw create-controller Book` 真正生成了 `BookController.groovy` 与其 Spec。

**注意:第 1–3 条只做到语法检查通过,没有在编辑器里实跑过。** 第 4 条的命令行形态已在真实
Grails 项目上验过,但同样没有从 VSCode UI 走过一遍。

### 未修

- ~~**Step Into 在内层调用返回后变成 Step Over**~~ —— **已修(2026-12-23,未发布;0.1.32 及以前仍有)**。**原因(trace 证实)**:
  `onAssistExit` 清掉这次单步的请求,只在调用方重装行断点;`inner` 退出时「进入」请求从 1 条变 0 条,`outer` 的进入没有任何事件。
  **修法**:`armEntriesAfterCall` 在调用方那条调用指令的**下一条指令**上放一个一次性断点,调用真正返回后(`onCallReturned`)才重装
  「进入」请求;这两步失败时在 Debug Console 打一行 `step into: cannot ...`,单步退回停下一行。**别改成 inner 一退出就重装**:试过,`.each` 会每次迭代都停。只对 Step Into 生效;F10 从 `inner` 出来停下一行,不进 `outer`。
  `onStep` 开头先清旧请求,否则被断点打断的 Step Into 会让随后的 Step Out 进入 `outer`。GSP:过滤器放宽到同一 views 根下的所有页面
  (`GspSource.pagesPattern`),页面类只认 `run` / `doCall`(`<clinit>`、`init()` 有行号但不是页面的行)。
  **验证**:`verifyProtocol` 116 过(新增 `StepChecks`,同一份源码按 Java、Groovy 4、Groovy 5 各跑一遍);7.2.5 与 8.1.1 上
  `outer(inner(x))` 停 `46 13 14 63 64 47`,taglib 与模板都能进,S1–S10 与修前逐行相同;隔离的真实 VS Code 窗口里真实按键 F11 也验过。
  **仍需多按几次**:标签属性先在同一行的闭包里求值;断点在页面第一个动态行时,先停在 `<body>` 闭包外的 `run()`。
- ~~**被断点打断的 Step Out 之后还会多停一次**~~ —— **已修(2026-12-24,未发布;0.1.32 及以前仍有)**。**原因**:Step Out 走 JDI 的
  `StepRequest`,`clearStepAssist` 只删断点拼出来的那些请求,不删它;之后按 F10 或 Continue,旧的 Step Out 完成时多停一次。
  **修法**:`onStep` 删**本线程**的 `StepRequest`,`onContinue` 删所有线程的。**别在 `onStep` 里全删**:单步也恢复所有线程,别的线程上
  没走完的 Step Out 应当照常停下(`StepChecks` 有双线程检查)。
- **在 GSP 末尾继续 F11 会停进没有源码的库代码**(同上)—— 自动续步的 500 次(`MAX_AUTOMATIC_RESTEPS`)用完之后,停在
  `io.micrometer`、`org.sitemesh`、`org.apache.grails` 里。
- **开 Caught Exceptions 时,一个逃出 action 的异常停三次**(同上)—— 最后一次在 controller 的第 0 行(生成的包装方法,没有行号表)。
- **已知限制(用户决定不处理)**:JVM 停在断点上时点 Stop,只会结束 `gradlew` 客户端;应用 JVM 与
  adapter 要等到 Continue 才会走。
- **已知限制**:`stopEverything` 会杀掉任何监听 5005 的 java 进程;端口不可配(Gradle 写死 5005)。
- **真实窗口单步(2026-10-12,dc-octo,工具栏点击;`dbgtarget8` 的 `index()`,断点在第 13 行
  `int a = 300` 与第 14 行(结束该 action 的 map 字面量))**:停在 13:1(Locals 只有 `this`;Watch `a` →
  `'a' is not defined in this frame`);Step Over → 14:1,Locals 与 Watch 里 `a = 300`;在第 14 行 Step
  Into → 无可见变化(仍 14:1,无可进入的);在第 14 行 Step Out 或 Step Over → 请求跑完(HTTP 200),
  不会停在框架调用方里(设计如此:step filter 不在项目源码之外停)。
- **Step Into 在没有可进入内容的行上什么也不发生**(合并前本地 adapter 的观察,合并后未重测;保留:文档记载的有意行为,改动有回归风险;
  以后用 `trace: true` 抓一份并重跑 S1–S10 矩阵时再看)。原先同批的另两个小怪现象(重复的
  `Grails: Debug App`、其它线程仍标 PAUSED)已修,见「已修(2026-10-11)」第 11、12 条。
- **热重载**:改源码不会自动生效,要重新编译并让类重载;已观察到重载后断点重新绑定且新值可见(见
  「已修(2026-10-11)」第 6 条),但触发重载的是什么不清楚。
- ~~**vsix 里还带着三个很小的 `.github/modernize/java-upgrade` hook 脚本**~~ —— `.vscodeignore` 现在含 `.github/**`;合并后的 vsix 核对过,里面没有 `.github`。
- **收紧 `looksLikeGrailsProject`**(见「已修(2026-10-11)」第 10 条的弱点)。
- Code Groovy 自己的 classpath init script 在 Grails 项目上会打无害的
  `Cannot mutate the state of configuration ':compileOnly'` 警告(它的 output channel,不是我们的)。
- ~~`devDependencies` 只声明了废弃的 `vscode: ^1.1.37`~~ —— origin/dev 已重建 devDependencies 与 lockfile;新 worktree 里要先 `pnpm install`,才能 lint / 跑 Node 测试。

### 本轮已修(0.1.18 本地)

- 开发依赖与 lockfile 已重建，移除废弃 `vscode` 包及占位测试；lint 能运行。
- GSP grammar 和语言配置已补，复用 VS Code 内建 HTML/Groovy/JS/CSS grammar。
- `grails.attach` 引用了未定义 `workspaceFolder`，输入地址就失败；已补工作区检查并实测连接。

## 开发

```bash
pnpm install
npm run build:server   # 必须:构建 dist/groovy-dap.jar,否则调试 adapter 起不来
# F5 启动 Extension Development Host
pnpm test              # Node 单元测试(37 项,2026-10-26 加了表达式求值设置 6 项、项目识别 8 项;含 mock vscode 的兼容别名 8 项;其中 GSP 的 5 项要 VSCODE_BUILTIN_EXTENSIONS=<VS Code>/Contents/Resources/app/extensions)
pnpm test:editor       # 独立 Grails 靶子 + 隔离 VS Code + Playwright(playwright-core 只在这里用,devDependency,不随 vsix 发布)
pnpm lint              # 0 error / 12 warning(都是 extension.js 里没用的 `err`)
(cd server && ./gradlew verifyProtocol)   # server/ 的无依赖检查(125 项,其中 42 项要 Groovy jar:取 Gradle 缓存或 `GROOVY_JARS`,找不到就报 skip;2026-10-25 加了 stepOut、捕获异常断点 + exceptionInfo、类晚加载的断点绑定三个 e2e,2026-10-26 加了 configurationDone 竞态的回归检查与表达式求值 E1 的检查);`./gradlew build` 也会跑
```

装到真实 VSCode 里试(不是 F5 那个 Extension Development Host,两者是两份代码):

```bash
npm run build:server
npx --yes @vscode/vsce package --no-dependencies --pre-release    # --no-dependencies 必须:仓库用 pnpm,
                                                    # 默认的生产依赖核对会炸
"/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code" \
  --install-extension grails-gradle-extension-0.1.31.vsix --force
```

装完必须 `Cmd+Shift+P` → `Developer: Reload Window`,否则跑的还是旧 extension;已经写进
output channel 的旧文本也不会回头重写,要重新 Run 一次才看得到新行为。

扩展**已经在 Marketplace 上**。**0.1.31(pre-release)已于 2026-10-12 发布**:`vsce publish` 返回
`Published gaolei8888.grails-gradle-extension v0.1.31`,用的是同一份已构建的 vsix(15 个文件,152.53 KB)。发布后立刻查询公共索引
仍是 0.1.29(Marketplace 审查中,不是失败),**不要因暂未显示而重复发布**;审查通过后(2026-10-12 当天)
`npx @vscode/vsce show gaolei8888.grails-gradle-extension` 已列出 0.1.31(pre-release)—— **列表出现已确认**。
**仍未核实**:从 Marketplace 实际装到的就是 0.1.31(没有在干净的 VS Code 里装过)。
发布经过(下次照做):Claude 的沙箱读不到用户在自己 shell 里 `vsce login` 存的凭据(Claude 这边 `verify-pat` 报 `TF400813`,用户那边通过),
所以**最后的 publish 由用户在自己的终端跑**,Claude 只负责构建、打包与事后核对:
`npx @vscode/vsce publish --pre-release --no-dependencies --packagePath grails-gradle-extension-0.1.31.vsix`
(终端里不要带 `!` 前缀,那是 Claude Code 的)。发布后撤销 PAT,并删掉 `vsce` 在钥匙串打不开时写的 `~/.vsce` 明文文件。
需要 PAT 时先 `npx @vscode/vsce login gaolei8888`(交互式,**别把 token 放进 argv**)。**当时定的做法(2026-10-12)**:把 `0.1.31` 作为 pre-release
做一次**更新发布**(不是首发):`npx @vscode/vsce publish --pre-release --no-dependencies`(版本号已写在 `package.json`,
所以**不要**用 `publish patch`,它会把版本顶到 0.1.32;`vscode:prepublish` 现在只构建 adapter);之后若要升为正式版,必须用另一个版本号
(预发布与正式版的版本号必须不同;VS Code 只支持 major.minor.patch,不支持 semver 后缀;奇偶约定只是官方建议,有意不遵循 ——
origin/dev 的旧说法「次版本号必须是奇数才算 pre-release」不准确,本次合并没有去核实官方文档)。PAT 的 scope 要
Marketplace → Manage,organization 必须选 All accessible organizations,否则 401。

`server/` 自带 gradle wrapper(**9.8.0**,2026-10-25 从 8.14.3 升上来),字节码目标是 17(`options.release = 17`),
宿主 JDK 17 起都行;**Gradle 8.14.3 跑不了 JDK 25**(`Unsupported class file major version 69`),9.x 可以(JDK 25.0.2 上 `./gradlew build` 实测通过)。
升级时 `build` 因 java 插件自带的 `test` 任务发现不到 JUnit 测试而失败,`build.gradle` 里已设 `failOnNoDiscoveredTests = false`。编译和运行都需要
`--add-modules jdk.jdi` —— 该模块不在默认根模块集合里。

本机依赖已修复。此前 pnpm virtual store 还指向移动前目录，`pnpm install --force` 后恢复。
编辑器测试默认靶子 `../grails-dap-testbed/dapspike`，一次只跑一个 suite。这台 Mac 上没有它，要用 `GRAILS_TESTBED` 指到加了 fixture 的副本；
macOS 上还要 `"window.menuStyle": "custom"`(脚本里还没有，见「0.1.32 在 7.2.5 / 8.1.1 上的复验」)。
具体环境覆盖参数、测试范围、输出位置见 `docs/testing.md`。

publisher 是 `gaolei8888`,marketplace id 是 `gaolei8888.grails-gradle-extension`。

图标是 `media/icon.png`,由 `scripts/make-icon.py` 生成(本机没有 PIL 也没有 ImageMagick,
所以那个脚本用 stdlib 直接写 PNG)。

## 本机环境坑

现在的开发机是 **macOS**(darwin,Apple silicon),`java` 是 **21.0.10**。`server/` 的
gradle toolchain 写的是 17,但 21 下 `./gradlew build` 实测能过(2026-08-31)。
这个 21 正好满足 Grails 8 应用的最低要求。

- `code` 这个 CLI shim 不在 PATH。要么用全路径
  `/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code`,要么在 VSCode 里跑
  `Shell Command: Install 'code' command in PATH`。**`code not found` 不等于没装 VSCode。**
- `node_modules/` 是 gitignore 的:新 clone / 新 worktree 要先 `pnpm install`(`--frozen-lockfile` 在合并时可用),之后 `npx eslint .` 才能跑。

历史坑(Windows 开发机时期,留作参照):`JAVA_HOME` 曾被设成
`C:\Users\gaole\bin\jdk-24\jdk-17.0.11`(两段路径粘连,目录不存在),任何 `./gradlew` 直接
`ERROR: JAVA_HOME is set to an invalid directory`,而 PATH 上的 `java` 是好的 —— 所以
`javac`/`java` 单独用毫无异常,只有 gradlew 炸。用 gradlew 前先 `ls "$JAVA_HOME"` 验一下。
