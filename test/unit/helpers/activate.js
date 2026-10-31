// extension.js activated against a mocked vscode, for tests that check this
// extension's logic rather than what VS Code does with it.
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const Module = require('node:module');

const extensionPath = require.resolve('../../../extension.js');
const CONFLICT = 'a DebugAdapterDescriptorFactory can only be registered once per a type';

let current; // the mock the next require('vscode') hands out
const realLoad = Module._load;
Module._load = function (request, ...rest) {
  return request === 'vscode' ? current : realLoad.call(this, request, ...rest);
};

class Emitter {
  listeners = new Set();
  event = listener => { this.listeners.add(listener); return { dispose: () => this.listeners.delete(listener) }; };
  fire(value) { for (const listener of this.listeners) listener(value); }
  dispose() { this.listeners.clear(); }
}

/** A vscode whose debug type `taken` already has a factory, as when Code Groovy owns it. */
function activateWith({ taken = [], folder, session, input, settings = {} } = {}) {
  const factories = new Map(), providers = [], trackers = new Map(), commands = new Map();
  const lines = [], dialogs = [], started = [], statusItems = [];
  const root = folder || fs.mkdtempSync(path.join(os.tmpdir(), 'legacy-type-'));
  const jar = path.join(root, 'dist', 'groovy-dap.jar');
  fs.mkdirSync(path.dirname(jar), { recursive: true });
  fs.writeFileSync(jar, '');
  const dialog = async text => { dialogs.push(text); };
  current = {
    EventEmitter: Emitter,
    StatusBarAlignment: { Left: 1 }, ViewColumn: { Beside: 2 }, ProgressLocation: { Notification: 1 },
    TreeItem: class { constructor(label) { this.label = label; } },
    ThemeIcon: class { constructor(id) { this.id = id; } },
    TreeItemCollapsibleState: { None: 0, Expanded: 2 },
    DebugAdapterExecutable: class { constructor(command, args) { this.command = command; this.args = args; } },
    DebugConfigurationProviderTriggerKind: { Initial: 1, Dynamic: 2 },
    Uri: { file: value => ({ fsPath: value }), parse: value => ({ fsPath: value }) },
    env: { language: 'en', openExternal() {} },
    extensions: { getExtension: () => undefined },
    commands: {
      executeCommand: async () => undefined,
      registerCommand: (name, handler) => { commands.set(name, handler); return { dispose() {} }; }
    },
    debug: {
      activeDebugSession: session,
      registerDebugAdapterDescriptorFactory(type, factory) {
        if (taken.includes(type) || factories.has(type)) throw new Error(CONFLICT);
        factories.set(type, factory);
        return { dispose() {} };
      },
      registerDebugConfigurationProvider(type, provider, kind) { providers.push({ type, provider, kind }); return { dispose() {} }; },
      registerDebugAdapterTrackerFactory(type, factory) { trackers.set(type, factory); return { dispose() {} }; },
      onDidChangeActiveDebugSession: new Emitter().event,
      onDidTerminateDebugSession: new Emitter().event,
      startDebugging: async (_folder, config) => { started.push(config); return true; }
    },
    workspace: {
      workspaceFolders: [{ uri: { fsPath: root }, name: 'target', index: 0 }],
      // settings: {'grails.debug.evaluate.timeoutMs': 2000, ...}; anything else is its default.
      getConfiguration: section => ({
        get: (key, fallback) => {
          const full = section ? `${section}.${key}` : key;
          return Object.prototype.hasOwnProperty.call(settings, full) ? settings[full] : fallback;
        }
      }),
      onDidChangeWorkspaceFolders: new Emitter().event,
      onDidCloseTextDocument: new Emitter().event,
      registerTextDocumentContentProvider: () => ({ dispose() {} })
    },
    window: {
      createOutputChannel: () => ({ appendLine: line => lines.push(line), show() {}, dispose() {} }),
      createStatusBarItem: () => { const item = { show() {}, hide() {}, dispose() {} }; statusItems.push(item); return item; },
      registerTreeDataProvider: () => ({ dispose() {} }),
      showWarningMessage: dialog, showInformationMessage: dialog, showErrorMessage: dialog,
      showInputBox: async () => input,
      activeTextEditor: undefined
    }
  };
  delete require.cache[extensionPath]; // fresh module state per activation
  const extension = require(extensionPath);
  const context = {
    subscriptions: [], asAbsolutePath: relative => path.join(root, relative),
    workspaceState: { get: (_key, fallback) => fallback, update() {} }
  };
  extension.activate(context);
  return { factories, providers, trackers, commands, lines, dialogs, started, statusItems, root, context };
}

module.exports = { activateWith, CONFLICT, extensionPath };
