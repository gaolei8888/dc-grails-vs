// grails.debug.evaluate.* reach the adapter as attach arguments, whichever way the
// session was started; a value written in launch.json wins over the setting.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const manifest = require('../../package.json');
const { activateWith, extensionPath } = require('./helpers/activate');

function resolveAttach(options, config) {
  const { providers, root } = activateWith(options);
  fs.mkdirSync(path.join(root, 'grails-app', 'controllers'), { recursive: true });
  const provider = providers.find(p => p.type === 'groovy-dap' && p.kind === undefined).provider;
  return provider.resolveDebugConfiguration({ uri: { fsPath: root } },
    { type: 'groovy-dap', request: 'attach', name: 'a', port: 5005, ...config });
}

test('an attach configuration gets the defaults: watches run code, 5 second timeout', () => {
  const config = resolveAttach({}, {});
  assert.equal(config.evaluateWatchRunsCode, true);
  assert.equal(config.evaluateTimeoutMs, 5000);
});

test('the settings are passed on', () => {
  const config = resolveAttach({ settings: {
    'grails.debug.evaluate.watchRunsCode': false,
    'grails.debug.evaluate.timeoutMs': 2000
  } }, {});
  assert.equal(config.evaluateWatchRunsCode, false);
  assert.equal(config.evaluateTimeoutMs, 2000);
});

test('a value written in launch.json wins over the setting', () => {
  const config = resolveAttach({ settings: {
    'grails.debug.evaluate.watchRunsCode': false,
    'grails.debug.evaluate.timeoutMs': 2000
  } }, { evaluateWatchRunsCode: true, evaluateTimeoutMs: 9000 });
  assert.equal(config.evaluateWatchRunsCode, true);
  assert.equal(config.evaluateTimeoutMs, 9000);
});

test('the attach a launch (or Debug App) hands over carries them too', () => {
  activateWith({ settings: { 'grails.debug.evaluate.timeoutMs': 3000 } });
  const { attachConfiguration } = require(extensionPath);
  const fromLaunch = attachConfiguration('/p', 5005, 'groovy-dap', 'Grails: Debug App', undefined,
    { evaluateWatchRunsCode: false });
  assert.equal(fromLaunch.evaluateWatchRunsCode, false, 'from the launch configuration');
  assert.equal(fromLaunch.evaluateTimeoutMs, 3000, 'from the setting');
});

test('Attach to Running App passes them', async () => {
  const { commands, started } = activateWith({
    input: 'localhost:5005', settings: { 'grails.debug.evaluate.timeoutMs': 4000 }
  });
  await commands.get('grails.attach')();
  assert.equal(started.length, 1, 'one session started');
  assert.equal(started[0].evaluateTimeoutMs, 4000);
  assert.equal(started[0].evaluateWatchRunsCode, true);
});

test('package.json declares the settings and the launch.json attributes', () => {
  const props = manifest.contributes.configuration.properties;
  assert.equal(props['grails.debug.evaluate.watchRunsCode'].default, true);
  assert.equal(props['grails.debug.evaluate.timeoutMs'].default, 5000);
  for (const debuggerEntry of manifest.contributes.debuggers) {
    for (const request of ['attach', 'launch']) {
      const attrs = debuggerEntry.configurationAttributes[request].properties;
      assert.ok(attrs.evaluateWatchRunsCode, `${debuggerEntry.type} ${request}: evaluateWatchRunsCode`);
      assert.ok(attrs.evaluateTimeoutMs, `${debuggerEntry.type} ${request}: evaluateTimeoutMs`);
    }
  }
});
