// Grails project detection and the Gradle 9 task guard. These run extension.js
// against an empty vscode stub: they only touch the file system helpers.
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const Module = require('node:module');

const realLoad = Module._load;
Module._load = function (request, ...rest) {
  return request === 'vscode' ? {} : realLoad.call(this, request, ...rest);
};
const ext = require('../../extension.js');
Module._load = realLoad;

function tree(files) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'grails-detect-'));
  for (const [name, content] of Object.entries(files)) {
    const file = path.join(root, name);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, content);
  }
  return root;
}

test('grails-app marks a project', () => {
  const root = tree({ 'grails-app/conf/application.yml': '' });
  assert.equal(ext.findGrailsProjectDir(root), root);
});

test('a real Grails build file marks a project', () => {
  const root = tree({ 'build.gradle': "id 'org.grails.grails-web'" });
  assert.ok(ext.looksLikeGrailsProject(root));
  const props = tree({ 'gradle.properties': 'grailsVersion=7.2.3' });
  assert.ok(ext.looksLikeGrailsProject(props));
});

test('merely mentioning grails does not', () => {
  const root = tree({ 'build.gradle': "// notes about grails\nplugins { id 'java' }" });
  assert.equal(ext.looksLikeGrailsProject(root), false);
});

test('an app one level down is found; two levels down is not', () => {
  const one = tree({ 'backend/grails-app/x': '' });
  assert.equal(ext.findGrailsProjectDir(one), path.join(one, 'backend'));
  const two = tree({ 'a/b/grails-app/x': '' });
  assert.equal(ext.findGrailsProjectDir(two), null);
});

test('hidden and node_modules directories are skipped', () => {
  const root = tree({ '.hidden/grails-app/x': '', 'node_modules/p/grails-app/x': '' });
  assert.equal(ext.findGrailsProjectDir(root), null);
});

test('a missing folder is not a project', () => {
  assert.equal(ext.findGrailsProjectDir('/no/such/dir'), null);
});

function wrapper(version) {
  return tree({
    'gradle/wrapper/gradle-wrapper.properties':
      `distributionUrl=https\\://services.gradle.org/distributions/gradle-${version}-bin.zip`
  });
}

test('gradleMajorVersion reads the wrapper', () => {
  assert.equal(ext.gradleMajorVersion(wrapper('9.8.0')), 9);
  assert.equal(ext.gradleMajorVersion(wrapper('8.14.3')), 8);
  assert.equal(ext.gradleMajorVersion(tree({})), null);
});

test('removed help tasks are unavailable only on Gradle 9+', () => {
  assert.ok(ext.taskUnavailable(wrapper('9.8.0'), 'components'));
  assert.ok(ext.taskUnavailable(wrapper('9.0.0'), 'dependencyManagement'));
  assert.equal(ext.taskUnavailable(wrapper('8.14.3'), 'components'), false);
  assert.equal(ext.taskUnavailable(wrapper('9.8.0'), 'bootRun'), false);
  assert.equal(ext.taskUnavailable(tree({}), 'model'), false); // unknown version: let Gradle answer
});
