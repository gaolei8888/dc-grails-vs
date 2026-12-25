# Change Log

## Unreleased

### Fixed

- **Step Into enters the remaining calls on a line.** On `outer(inner(x))` it entered
  `inner`, and after `inner` returned it went to the next line without entering
  `outer`. It now visits `inner`, then `outer`, then the next line; the same for
  `a(b(c(x)))` and `x.foo().bar()`. Inside a `.each` closure it still stops for the
  first iteration only.
- **Step Into from a GSP reaches the project's tag libraries and templates.** The
  tag's attributes are evaluated first, so it takes a second press.
- **Step Out no longer stops at places left over from a step that a breakpoint
  interrupted.**
- **An interrupted Step Out no longer causes a stop later.** When a breakpoint stopped
  the program before a Step Out had finished, the next Step Over, Step Into or Continue
  could still stop where that Step Out would have ended.

Step Over and Step Out do not enter calls: Step Over out of `inner` goes to the next
line, not into `outer`.

## 0.1.32 (pre-release) — 2026-11-08

### Changed — read this before upgrading

- **The Debug Console and Watch can run code in the application.** An expression
  that cannot be answered by reading (a method call, a closure, a GORM query) is run
  by the application's own `GroovyShell` while it is stopped. Breakpoints are switched
  off while it runs; it is stopped after `grails.debug.evaluate.timeoutMs`
  (default 5000). Set `grails.debug.evaluate.watchRunsCode` to `false` to keep Watch
  read-only. Hover never runs code. An expression that is waiting on a lock held by
  another stopped thread lets that thread run, and the Debug Console says which.
- **The application does not start running until breakpoints are set.** A
  `--debug-jvm` application is held at its start until the debugger has sent its
  breakpoints, so breakpoints in start-up code (`BootStrap`) stop reliably.
  A breakpoint whose class is not loaded yet shows as unverified until it loads.
- Changing a variable is still literals only; 0.1.31's note that `valueOf` is the
  only code the debugger runs in the application no longer holds (see above).

### Added

- **Expressions without running code** in Watch, hover, the Debug Console,
  conditions and logpoints: arithmetic with Groovy's number rules (`0.1 + 0.2` is
  `0.3`, `100 / 8` is `12.5`), string `+`, comparisons, `&& || !`, `?:`, `?.`, the
  ternary, negative and computed indexes, `size()` / `length()` / `isEmpty()`.
  A condition that cannot be evaluated is reported on the breakpoint.
- **Values shown as values**: `BigDecimal` (any size), `BigInteger` and enum
  constants instead of an object id.
- **Map keys with their type**: a key that is not a string is named with its type,
  e.g. `STANDARD (Tier)` or `7 (Integer)`. `map[key]` looks up number, boolean and
  enum keys the way Groovy's `get` does; a missing one is `null`.
- Settings `grails.debug.evaluate.watchRunsCode` and `grails.debug.evaluate.timeoutMs`.
- **For coding agents**: the adapter jar has an MCP mode
  (`java --add-modules jdk.jdi -jar groovy-dap.jar --mcp`), see the README. The
  extension does not register it; it is set up by hand.

### Fixed

- A breakpoint stop announced before `configurationDone` could be resumed by it,
  leaving the debugger showing a stop while the thread ran.
- Grails project detection needs a real Grails marker in the build files, not just
  the word "grails", and finds an application one folder down.
- The Gradle tasks Gradle 9 removed (`components`, `dependentComponents`, `model`,
  `dependencyManagement`) are hidden when the wrapper uses Gradle 9 or later.

### Verified

In a real VS Code window (Grails 8.0.0, JDK 25.0.2): a stop in start-up code, values
and map entries in Variables, Watch expressions, Debug Console calls run in the
application, hover. Not on Grails 7, Windows or Linux.

## 0.1.31 (pre-release) — 2026-10-12

This release merges the 0.1.14 - 0.1.30 line (conditional breakpoints, logpoints,
data breakpoints, GSP, the exception explainer; entries below) with the
built-in debug adapter work done in parallel.

### Breaking

- The debug type is now `groovy-dap`, not `groovy`; new launch configurations and the
  Select debugger entry use `groovy-dap`. A `launch.json` entry with
  `"type": "groovy"` (0.1.29 or earlier) still works as a compatibility alias, see
  Fixed, **except on machines with another Groovy extension that owns `groovy`**
  (Code Groovy does; VS Code allows one debug adapter per type). There the entry must
  be changed to `"type": "groovy-dap"`. The `grails.debug.adapter` setting keeps its
  values (`groovy` / `java`).

### Added

- **Grails 8 support**: tested against Grails 7.2.3 and 8.0.0 (Grails 8 needs Java 21
  or newer to run the application).
- **A `Grails: Debug App` launch configuration**, so the Run and Debug button starts
  the app and attaches. A second launch while a debugger is attached is refused with
  a warning instead of starting a second app.
- **JDK discovery** when `JAVA_HOME` is missing: the extension searches for one
  instead of hitting the macOS `java` stub.
- Clearer errors when the adapter build fails.
- Features carried in from the 0.1.14 - 0.1.30 line: conditional breakpoints,
  logpoints and hit counts, data breakpoints, GSP debugging, and the
  exception explainer (see the entries below). The merge itself did not exercise
  them in a real VS Code window.

### Changed

- The Grails status bar items appear only in a Grails workspace.
- Watch, hover and the Debug Console read variable paths (`a.b.c`, `list[0]`,
  `map['k']`) without running code in the application. Operator characters inside
  a quoted key (`params['user-id']`) are no longer mistaken for operators.
- Step Over and Step Into are built from breakpoints (the 0.1.30 line's design), which
  changes what earlier local builds of this line did, measured on Grails 7.2.3 and 8.0.0:
  after a method returns, stepping stops on the next line (not mid-line); Step Into
  now enters `@Transactional` methods; Step Into on a `.each` line stops only on the
  first iteration (earlier builds stopped on i=1,2,3; 5 stops per request instead
  of 7 in the nested-closure scenario); Step Into needs `sourcePaths` to be the
  source folders the extension passes (the application root alone enters nothing).
  On a cold JVM, Step Into still enters the closure (`closure3.doCall:23`).
- Changing a variable accepts literals only. Putting a number into a boxed or
  `Object` slot runs `valueOf` on one of the JDK box classes in the application, and
  nothing else (the only code the debugger ever runs there).

### Fixed

- `"type": "groovy"` in a `launch.json` written for 0.1.29 or earlier works again as a
  compatibility alias of `groovy-dap`: same adapter, same attach and launch handling,
  same exception explainer. It is registered only when no other extension owns the
  `groovy` type; otherwise the alias is skipped with one line in the "Grails - Debug"
  output channel (no dialog) and `groovy-dap` is the only name. The alias is listed as
  "Grails (Groovy debugger, legacy `groovy` type)" and offers no templates, so
  Select debugger and new `launch.json` files still suggest only `groovy-dap`.
  Checked with a mocked VS Code only, not in a real window.
- Activation no longer fails when another extension already owns the debug type
  `groovy`; the adapter is registered as `groovy-dap`, and the exception explainer
  follows it.
- Step Into on a cold JVM no longer skips the closure body (`org.apache.juli.*` is
  excluded from stepping).
- The variables pane no longer shows `<error>` when stopping at the start of a
  closure; a variable that cannot be read yet is left out, and evaluating it says it
  is not readable yet instead of reporting an unknown name.
- Other threads no longer stay marked PAUSED after stepping: the `continued` event
  is now sent before the program is resumed, for continue and for every step.
- The `Grails: Debug App` entry is no longer offered twice.

### Removed

- The Run QA panel and everything built for it in 0.1.19 - 0.1.30 is removed from
  this version: the panel itself, its browser (Playwright) cases, AI browser-case
  drafting, the generated Domain/H2 specs, and the test-identity bypass. The
  `Grails: Run QA` command no longer exists. Existing `.grails-qa/` folders in your
  projects are left untouched; delete them by hand if you do not need them. The
  0.1.19 - 0.1.30 entries below stay as history.

### Known limitations

- Stop while paused at a breakpoint only ends the Gradle client; the application
  and the adapter stay until you Continue.
- Hot reload needs a recompile; saving a source file alone changes nothing.
- Step Into on a line with nothing to enter does nothing.
- Editing a value from Watch (`setExpression`) is not supported yet; use the
  Variables pane.
- Not yet verified: F5, the F10/F11 keys, hover, and Windows / Linux.

## 0.1.30 — pre-release (local)

- Generate browser QA drafts with a user-selected VS Code language model using
  bounded controller, view and Domain source excerpts. Review/edit drafts before
  applying them; preserve Domain expectations and back up the previous plan.
- Execute validated click, fill, select, check and assertion steps in the local
  browser, with step logs, screenshots and failures. Show the browser by default
  in the QA panel, including runs that reuse a selected test identity.
- Handle missing providers, cancellation and invalid model output explicitly;
  model output cannot execute JavaScript or shell commands.

## 0.1.29 — pre-release (2026-09-08)

- Distinguish an empty username search from a test database with no users.
  Show result counts and guidance next to the selector, add Clear filter, and
  clear stale searches when reloading or switching tenants.
- Put the user selector before optional search controls and scroll loaded
  choices into view even when the Output panel reduces the available space.

## 0.1.28 — pre-release (local fix)

- Enumerate tenants inside a read-only transaction so custom resolvers using
  DetachedCriteria without their own transaction have a Hibernate session.
- Log identity discovery failures in QA output and reject redirects/non-JSON
  responses without forwarding the QA capability.
- Disable the security chain's servlet registration only in the protected local
  Skip process, retaining security services even when test configuration replaces
  the external filter-chain override.

## 0.1.27 — pre-release (local fix)

- Load test users and tenants from the running project's test database for Skip
  authentication. Show a tenant selector only when multi-tenancy is detected,
  with tenant-scoped username search/pagination and explicit empty-list errors.
- Reuse the discovery process for the QA run. Bind tenant and request context
  before loading the selected user, support session resolver attribute names,
  and record the chosen tenant in the report.
- Keep discovery behind the per-run QA capability; return username projections
  without password fields. Cancel/close/target changes release the process/lock.

## 0.1.26 — pre-release (local fix)

- Skip authentication now accepts a test username without a password and loads
  the project's principal and roles for QA requests, supporting `currentUser`.
  Scope the identity to the tool-owned loopback test process and QA browser.
- Add a short use-case description for every Domain and browser result, shown
  in the QA panel and JSON report without replacing frozen expectations.
- Print browser failure details in QA output and explain remaining login redirects.
- Add real current-user/role checks to the fixture and identity isolation checks.

## 0.1.25 — pre-release (local fix)

- Keep Spring Security and REST service beans enabled during local QA bypass;
  bypass HTTP filters for that process instead of disabling the whole plugin.
- Report the missing Spring bean name in startup failures. Extend the real
  fixture with a dependency on the REST plugin's tokenStorageService.

## 0.1.24 — pre-release (local fix)

- Default UI app launch to the project's Grails test environment and database.
  Preserve its datasource settings and migrations; temporary H2 is opt-in via
  the target selector or `ui.database: "h2"` / `--database=h2`.
- Allow project-configured multiple test datasources. Keep isolated Domain
  constraint/H2 tests separate from application UI database selection.
- Remove ANSI color/control sequences from QA logs and output while retaining
  error text and credential redaction.

## 0.1.23 — pre-release (local fix)

- Detect fatal Spring Boot startup failures immediately, stop the owned QA
  process and write the current report even when background services keep the
  failed application alive. Explain migration SQL failures on temporary H2.

## 0.1.22 — pre-release (local fix)

- Stop treating `excluded-datasources` and commented examples as multiple
  datasource declarations. Refresh launch capability gaps without changing
  frozen test expectations.
- Print Domain passed/failed/skipped counts and the execution error separately.

## 0.1.21 — pre-release (local fix)

- Supply H2 for QA inventory/tests and temporary QA application launch when
  absent from the task runtime. Keep the application's dependency graph and
  build files unchanged; retain an existing H2 driver when present.
- Remove the fixture's H2 dependency so regression tests cover this case.

## 0.1.20 — pre-release (local fix)

- Fix QA failing to start Gradle in Windows environments that disable implicit
  current-directory executable lookup. Invoke the workspace wrapper explicitly.
- Add a regression test reproducing the failure, including paths and arguments
  containing spaces.

## 0.1.19 — pre-release (2026-09-06)

- Add Run QA panel and standalone CLI: runtime Domain inventory, frozen
  constraint tests, real Hibernate/H2 persistence and simple uniqueness.
- Add browser page/form checks, screenshots and explicit coverage gaps.
- Detect Grails Spring Security: test credentials through real login,
  per-project/target SecretStorage, or authentication bypass only on a
  temporary local QA instance. Existing servers cannot bypass security.
- Bundle Playwright driver without browser binaries. Add an isolated Grails
  fixture, real QA editor tests and frozen-baseline mutation regression.

## 0.1.18 — pre-release (local build, not published)

### Added

- GSP syntax highlighting: HTML, Grails/custom tags, attribute expressions,
  nested Groovy closures, directives, scriptlets and GSP comments. Embedded
  JavaScript/CSS retain their grammars. Block comments use `%{-- … --}%`.
- **Grails: Explain Exception** and **Grails: Show Exception Context**. An
  exception stop exposes a status bar action. Choose an available VS Code model
  to explain the exception using application frames and nearby workspace source.
  Responses stream into a read-only document; cancellation, resume, provider
  errors and missing models are handled. No locals or Grails request/session
  values are collected, and nothing is sent automatically.
- Real VS Code/Grails regression tests with screenshots and protocol artifacts,
  plus TextMate grammar and simulated-provider tests.

### Fixed

- Attach to Running App referenced an undefined `workspaceFolder` and failed
  after accepting the address. It now resolves and validates the workspace first.
- Replaced stale development dependencies and the placeholder test with working
  lint, unit and editor-test commands.

### Changed

- Requires VS Code **1.90+** for the Language Model API.
- Live model generation remains unverified; real exception capture and the
  missing-model path were tested in VS Code, streaming paths with a test provider.

## 0.1.17 — pre-release

### Added

- **Data breakpoints.** Right-click a field in the variables pane and choose
  Break on Value Change: the debugger stops where the write happens and says what
  the value was and what it is about to become. Watching a field is something the
  JVM does itself, so nothing is run in your application to arm one. It watches
  the object you pointed at, not every instance of its class. Measured on a
  service singleton: `dapspike.SpikeService.touches: 0 -> 1`, then `1 -> 2`, each
  stopping on the line that wrote it.
- **Grails: Attach to Running App.** Asks for a host and port and attaches. Until
  now the only ways in were Debug App, which starts the application itself, and a
  hand-written launch configuration — which left no route to an application
  already running: a war on a server, one started from a terminal, one in a
  container. The last target is remembered per workspace.

## 0.1.16 — pre-release

### Added

- **A GSP breakpoint binds against an application running from a war**, not only
  one running from the sources you have open. A page's class is named after its
  path, so the same page is a different class in a deployment —
  `ServletContext_resource___WEB_INF_grails_app_views_spike_page_gsp_` where the
  sources give `C__Users_..._views_spike_page_gsp` — and the breakpoint used to
  stay hollow. What both names contain is the path below `views`, and that is
  what is matched on now, requiring exactly one page to match so nothing is
  guessed. Call stacks resolve back to your copy of the file the same way.

## 0.1.15 — pre-release

### Fixed

- **Step into produced nothing at all, in any project with more than one
  top-level package.** The method entry request it arms carried one class filter
  per package, and JDI ANDs the filters on a request rather than OR-ing them, so
  a class had to be in every package at once. With a single package — which is
  what the one project this was measured on had — it worked, and it silently
  stopped working the moment there were two. One request per pattern now.
- **Step over inside a GSP no longer stops twice on one line of markup.** It
  compared generated line numbers, and one page line is several generated lines:
  stepping off page line 4 stopped on page line 9, then on page line 9 again,
  with the highlight not moving. It compares the line you see now.

### Added

- **Step into enters a GSP tag body.** A page compiles into a class in the
  default package, which no package filter can match, so stepping into
  `<g:each>` or a custom tag never reached the closure the body compiled into.
  Measured: from the line that invokes the body, into the body at the page line
  it starts on.
- An icon, so the Marketplace listing is not a placeholder letter. Three bars and
  a play triangle, the same glyph as the activity bar, rasterised by
  `scripts/make-icon.py` — deliberately not the Grails logo, which is a
  trademark.

### Note

- **Grails 7.2.3 does not precompile GSPs at all.** There is no `compileGsp`
  task, and a packaged war carries the page source rather than a compiled class,
  so the precompiled-page machinery inside Grails is never exercised by this
  version's build and nothing here needs to read it. Pages are compiled at
  runtime in a war exactly as in a development run.

## 0.1.14 — pre-release

### Added

- **Breakpoints bind in `.gsp` files.** A page line stops on the right line, the
  call stack shows the `.gsp` and the page's own line numbers, and the Grails
  scope and variables work there as anywhere else.
- There is no SMAP behind this. A GSP compiles to a class named after the page's
  path with every non-alphanumeric character turned into an underscore, reporting
  no source file and no second stratum, and the only mapping that exists at
  runtime is an `int[]` field on `GroovyPageMetaInfo`, indexed by generated line
  and valued by page line. It is read as a field, so nothing runs in the
  application to place a breakpoint.
- **A page line stops once**, not two or three times. One line of markup becomes
  several generated statements across several classes — `${item * 2}` is a call
  and a closure on one generated line, in two classes — so the breakpoint goes on
  the outermost class that owns any of them, at the first line it owns.
- A GSP line that generates nothing, a closing tag or blank markup, says so on
  the breakpoint once the page has been compiled. Before that it says the page
  has not been compiled yet, which is the only true answer: a GSP is compiled the
  first time it renders.

### Note

- **Precompiled GSPs are not supported.** A production build compiles pages ahead
  of time and keeps their line numbers in a resource file rather than in memory;
  this reads the in-memory matrix, which is what a development run has.

## 0.1.13 — pre-release

### Fixed

- **Stepping two stopped threads no longer loses one of them.** The requests a
  step is built from lived in one set, so stepping a second stopped thread
  deleted the first thread's and it never stopped again — its request ran to
  completion while the debugger waited. With every thread stopped at a
  breakpoint, which is how this debugger stops, having two of them and stepping
  either is ordinary rather than a corner. Measured with two requests in flight:
  five stops each, interleaved, where before the second thread took over
  entirely.

## 0.1.12 — pre-release

### Added

- **Change a value while stopped.** Locals, fields, array elements and map
  entries that already exist can be set from the variables pane; numbers,
  strings, booleans and null. Measured end to end: setting `seed` from 4 to 7 at
  the top of a service method changed the response the application returned.
- A local a closure captured is written inside its `groovy.lang.Reference` rather
  than over it. Replacing the box would leave the closure holding the old one, so
  the program would not see the change.
- A map entry is changed by writing the entry itself, which is the write `put`
  would do for a key that is already there. A key that is not there cannot be
  added this way, and says so rather than appearing to work.

### Note

- **Making a boxed number calls `valueOf` in the application.** JDI will not put
  an int into a slot typed `java.lang.Integer`, and Groovy types nearly
  everything that way, so setting a variable would otherwise be able to change
  almost nothing. This is the one place the adapter runs code in the target: it
  is limited to `valueOf` on the eight JDK box classes, which take no locks and
  have no side effects, and it runs single-threaded. Reading — a hover, a
  logpoint, a condition, the pane — still never runs anything.

## 0.1.11 — pre-release

### Added

- **Conditional breakpoints**, for comparisons: `params.id == '5'`, `i > 3`,
  `user.name != null`. A full condition means compiling a Groovy expression and
  running it inside the application, but the conditions people type are two
  paths or literals around an operator, and paths were already readable. Names
  from the Grails scope work here too, so `params.action == 'index'` is a
  condition although `params` is not a local. Anything else — a call, arithmetic,
  a closure — is reported on the breakpoint, and such a breakpoint stops every
  time rather than never: a breakpoint that silently never fires reads as a
  broken debugger.
- **Step into enters a `@Transactional` method.** It could not before: the entry
  runs through Grails' transaction template, so the step completed back on the
  calling line, having run the whole method. Entering one of the project's own
  methods is now asked for directly instead of stepped towards. Stepping into
  `(1..3).each { i ->` lands in the closure body.

### Fixed

- **A step no longer skips the last line of a method.** The lines it armed took
  only the first bytecode of each line, and Groovy compiles a statement twice
  under one line number with the second copy often the one that runs — so the
  armed copy never executed and the step came out in the caller instead. Present
  since 0.1.9, where it went unnoticed because the method measured there happens
  to run the first copy of every line.
- When a condition and a hit count are both set, the count advances only when the
  condition was true, so `i > 1` with `=2` stops the second time `i > 1` holds.

### Note

- **Step out was verified for the first time**, having never been executed
  before: it walks the three line-less frames Grails puts between a transactional
  method and its caller, and stepping out of the outermost frame of your own code
  runs on, there being nothing above it to stop in.

## 0.1.10 — pre-release

### Added

- **Logpoints.** A breakpoint with a log message prints and carries on instead of
  stopping — right-click in the gutter, Add Logpoint. `{expressions}` in braces
  are read the same way a hover is, so `iteration {i}, so far {doubled}` prints
  `iteration 2, so far [105, 106]`. Being able to see a value on every pass
  without stopping the application on every pass is most of what print debugging
  was for, and unlike a `println` it does not need a recompile or a restart.
- Lists and maps are written out in a log line rather than shown as an object id.
  The pane can say `ArrayList (id=14513)` and let you expand it; a line of text
  cannot. Capped at eight entries and two levels deep.
- **Hit counts.** `>`, `>=`, `=`, `<`, `<=` and `%` with a number, and a bare
  number meaning "from this hit onward" — so `=100` stops on the hundredth
  iteration only, and `%10` on every tenth. The count is of hits that were going
  to stop, so the duplicate a doubly-compiled Groovy line produces does not
  advance it. A hit count that cannot be read says so on the breakpoint rather
  than being ignored, which would look like the debugger stopping when it should
  not.

## 0.1.9 — pre-release

### Fixed

- **Step over no longer runs to the end of the method.** Issued partway through a
  line -- which is exactly where a returning call leaves you -- a JDI step over
  produced no event at all here: the remaining lines ran and the next event arrived
  once the frame had popped. Three attempts at characterising when it does that
  came to nothing (exclusion filters, count filters, and the position within the
  line each ruled out by measurement), so step over no longer uses JDI stepping.
  It says what a step over means directly: a breakpoint on the first location of
  every other line of the method, plus a method exit for the return, whichever
  comes first.
- Returning from a call now continues in the caller rather than stopping twice on
  the line being returned from, and climbs past the wrapper frames Grails puts
  between a transactional method and its caller, which have no line numbers to
  stop on.

## 0.1.8 — pre-release

### Added

- **Hover and watch**, for anything shaped like a path: a name, a field chain, a
  map key, an index. Names from the Grails scope resolve as well, so `params` and
  `request` answer in a hover although neither is in the source.
- Read rather than run. A call, an operator or a closure is refused by name and
  with the reason, because running code in the application to answer a hover can
  deadlock it or change what is being looked at -- and reporting "no such field"
  about `list.size()` would be a wrong answer about something that exists.

## 0.1.7 — pre-release

### Added

- **A Grails scope in the variables pane**, beside Locals, whenever the stopped
  thread is serving a request: `params`, `request`, `response`, `session`. These
  are the things you are usually stopped to look at, and none of them is a local
  or a field of anything on the stack — they belong to a GrailsWebRequest that
  Spring keeps in a thread local. It is read by walking the thread's own
  ThreadLocalMap, field by field; calling getRequestAttributes() would be one line
  but means running code in the application to describe it.
- **Maps show their entries.** `params` now reads as `controller`, `action`, `id`
  rather than as a wrapper around a table, a size and a modCount. Walked out of
  the entry table rather than by calling entrySet(), and GrailsParameterMap
  unwraps to the map it holds.

## 0.1.6 — pre-release

### Fixed

- Breakpoints no longer accumulate dead requests across Spring Boot devtools
  restarts. A restart prepares every application class again in a new class
  loader, and the breakpoints rebound to it correctly — but the previous requests
  were left behind, two per breakpoint per restart, pointing into a class loader
  nobody holds any more. They are dropped when the class name comes back.

### Note

- **Devtools restarts do not break breakpoints.** Earlier documentation here said
  they did and advised turning devtools off. That was never tested and it is
  wrong: a restart happens inside the same JVM, so the debug connection survives,
  and the standing class-prepare request rebinds every breakpoint as the new class
  loader prepares the classes. Verified by hitting a breakpoint, triggering a
  restart, and hitting the same breakpoint again.

## 0.1.5 — pre-release

### Changed

- The README asks anyone who uses, clones or builds on this to star it.

## 0.1.4 — pre-release

### Changed

- The status bar controls drop their colour while a debug session is running.
  VSCode paints the whole bar with its own debugging colour for the length of a
  session, and coloured text on that background reads worse than plain text, not
  better. Green and red are back as soon as the session ends.
- The README lists the Marketplace, source, issue and changelog links.

## 0.1.3 — pre-release

### Changed

- Named DC-Grails-VS rather than Grails, in the Marketplace listing, the
  extensions list and the activity bar. "Grails" is the framework's name, not
  this extension's.

## 0.1.2 — pre-release

### Added

- **A domain object in the variables pane shows its own properties.** GORM works
  through Groovy traits, and a trait's fields are compiled into every implementing
  class under a mangled name that carries no dollar sign, so the existing filter
  did not catch them: a domain class with one property arrived carrying
  `..._GormValidateable__errors`, `..._GormValidateable__skipValidate` and
  `..._DirtyCheckable__$changedProperties`. `id` and `version` stay, being the
  ones that mean something.
- A null value shows its declared type rather than nothing, so an unsaved `id`
  reads as `java.lang.Long` instead of as `null : null`.
- **Grails: Debug Tests**, which runs `gradlew test --debug-jvm` and attaches to
  the test JVM. Spock specs could not be debugged at all before. The spec in the
  active editor is offered as the `--tests` filter, since a whole run stopping on
  the first breakpoint in a shared helper is not what you want when you are
  looking at one failure.

- **Exception breakpoints**, caught and uncaught, from the Breakpoints section of
  the Run and Debug view. Filtered by the same rule as stepping -- the throw site
  has to be in a file under the project's source roots -- because a Grails request
  throws and catches its way through startup and dispatch, and stopping for every
  one of them is not a debugger anyone can use. The exception's message is read as
  a field rather than by calling getMessage(), since invoking a method in the
  target to describe a stop means resuming it to do so.

## 0.1.1 — pre-release

### Fixed

- An empty console window opened in front of the editor on every run. Sending the
  build's output to a file rather than a pipe means Windows allocates a console
  for it, and spawn does not hide one by default.

## 0.1.0 — pre-release

### Added

- **A debug adapter for Groovy.** Breakpoints now bind in `.groovy` files, which
  the Java debugger cannot do because it resolves class names through JDT and JDT
  does not index Groovy. In attach mode the adapter asks the running JVM which
  class owns a line rather than parsing anything, so closures — nested ones
  included — and methods rewritten by Grails' AST transforms work without special
  handling.
- A breakpoint on a line that carries no bytecode, such as a method signature,
  moves down to the first line that does and reports where it went.
- Variables captured by a closure are shown as their values instead of the
  `groovy.lang.Reference` they are boxed in.
- Stepping skips the Groovy runtime, reflection, Grails' transaction template and
  the servlet container, and stops only in files under the project's source roots.
- A **Grails** view in the activity bar with the commands people reach for,
  grouped, and Run / Debug / Stop in the status bar.
- `grails.run.command`, `grails.run.debugCommand`, `grails.run.env` and
  `grails.run.args`, for projects that boot through a wrapper script rather than
  gradlew directly.

### Fixed

- **All 199 commands ran the wrong thing.** They built `gradlew -Pargs="<name>"`,
  which sets a project property and names no task, so Gradle ran its default task
  and printed help. Gradle tasks are passed as tasks now, and Grails' own commands
  go to `grailsw`, the Grails CLI wrapper that projects carry next to `gradlew` --
  code generation is not a Gradle task at all, and asking Gradle for one answers
  "Command not found for name: create-controller".
- **Debug attached on a three second timer**, which loses to Gradle's configure and
  compile phases on a cold start. It now waits for the JVM to report that it is
  listening, and takes the port from that line.
- **Stop left the application running.** Gradle forks the app from its daemon, and
  the daemon is reused between builds -- so the app descends from the process this
  extension started only when that build happened to start a fresh daemon, and
  killing the process tree left it running the rest of the time, holding the debug
  port and 8080. Measured: the app JVM's parent was the daemon, whose own parent
  was a launcher from an earlier build. Stop now kills the tree and, separately,
  whatever JVM holds the ports the app announced.
- **Debug App checks the debug port first.** A JVM that cannot open it produces a
  build that stops after `:findMainClass` and prints nothing, which reads as a
  hang. It now says what holds the port and offers to stop it.
- Builds streamed through `exec` were killed once their output passed 1 MB, which a
  Grails log reaches in minutes.
- Dismissing the argument prompt no longer runs the command anyway.
